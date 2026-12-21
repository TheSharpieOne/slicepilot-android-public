package world.yemyat.slicepilot.cloud

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/**
 * Cloud printing to Bambu Lab printers through Bambu Cloud REST + S3 storage:
 *  1. Pack `.gcode` into a Bambu `.gcode.3mf` + lightweight config `.3mf` when needed.
 *  2. `POST /v1/iot-service/api/user/project` → `project_id`, `model_id`, `profile_id`,
 *     presigned S3 `upload_url`, and `upload_ticket`.
 *  3. `PUT` config `.3mf` to presigned S3 URL (SigV2: NO `Content-Type` header).
 *  4. `PUT /v1/iot-service/api/user/notification` + poll `GET …/notification?action=upload&ticket=…`
 *     until `"message": "success"`.
 *  5. `GET /v1/iot-service/api/user/upload?models=<model_id>_<profile_id>_1.3mf` → presigned S3 URL.
 *  6. `PUT` full `.gcode.3mf` to S3 (NO `Content-Type` header).
 *  7. `PATCH /v1/iot-service/api/user/project/<project_id>` registering the S3 URL and MD5.
 *  8. `POST /v1/user-service/my/task` (`mode: "cloud_file"`) with `X-BBL-Client-Name: BambuStudio`
 *     and matching `X-BBL-OS-Type: linux` so Bambu Cloud dispatches the signed `project_file`
 *     MQTT command to the printer.
 */
class BambuCloudPrintManager(
    private val cloud: BambuCloudClient,
) {
    private val http by lazy {
        SharedHttpClient.base
            .newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    suspend fun print(
        printer: CloudPrinter,
        gcode: File,
        slots: List<PrintSlot> = emptyList(),
        bedLeveling: Boolean = false,
        estimatedSeconds: Int = 0,
        estimatedGrams: Float = 0f,
        filamentInfo: FilamentInfo? = null,
        onStatus: (String) -> Unit,
    ): CloudResult<String> =
        withContext(Dispatchers.IO) {
            if (!gcode.exists() || gcode.length() <= 0L) {
                return@withContext CloudResult.Err(AppStrings.get(R.string.cl_bambu_sliced_file_missing))
            }
            val token = cloud.accessToken
            if (token.isBlank()) {
                return@withContext CloudResult.Err(AppStrings.get(R.string.cl_bambu_sign_in_to_print_on, printer.name))
            }
            val uid = cloud.resolveUidAndProfile()
            val api = cloud.apiHost

            val baseName = sanitizeBaseName(gcode.name)

            onStatus(AppStrings.get(R.string.cl_bambu_status_preparing_3mf))
            val packed =
                try {
                    prepareBambuPackages(
                        gcode = gcode,
                        baseName = baseName,
                        modelCode = printer.modelCode.ifBlank { "BL-P001" },
                        nozzleDiameter = printer.nozzleDiameter ?: 0.4f,
                        estimatedSeconds = estimatedSeconds,
                        estimatedGrams = estimatedGrams,
                        slots = slots,
                        filamentInfo = filamentInfo,
                    )
                } catch (e: Exception) {
                    return@withContext CloudResult.Err(AppStrings.get(R.string.cl_bambu_package_3mf_failed, e.message ?: e.javaClass.simpleName))
                }

            try {
                val md5Upper = md5HexUpper(packed.main3mf)

                // [A] Create cloud project
                onStatus(AppStrings.get(R.string.cl_bambu_status_creating_project))
                val project =
                    when (val r = createProject(api, token, uid, baseName)) {
                        is CloudResult.Ok -> r.value
                        is CloudResult.Err -> return@withContext r
                    }

                // [B] Upload lightweight config 3MF to S3 (SigV2: omit Content-Type)
                onStatus(AppStrings.get(R.string.cl_bambu_status_uploading_metadata))
                when (val r = s3PutFile(project.uploadUrl, packed.config3mf)) {
                    is CloudResult.Ok -> {}
                    is CloudResult.Err -> return@withContext r
                }

                // [C] Notify upload complete + [D] Poll until server finishes indexing
                if (project.uploadTicket.isNotBlank()) {
                    when (val r = notifyUpload(api, token, uid, project.uploadTicket, packed.config3mf.name)) {
                        is CloudResult.Ok -> {}
                        is CloudResult.Err -> return@withContext r
                    }
                    when (val r = pollUpload(api, token, uid, project.uploadTicket)) {
                        is CloudResult.Ok -> {}
                        is CloudResult.Err -> return@withContext r
                    }
                }

                // [G] Request presigned S3 URL for full sliced 3MF
                onStatus(AppStrings.get(R.string.cl_bambu_status_uploading_file))
                val modelSlot = "${project.modelId}_${project.profileId}_1.3mf"
                val mainS3Url =
                    when (val r = getUploadUrl(api, token, uid, modelSlot)) {
                        is CloudResult.Ok -> r.value
                        is CloudResult.Err -> return@withContext r
                    }

                // [H] Upload full .gcode.3mf to S3 (SigV2: omit Content-Type)
                when (val r = s3PutFile(mainS3Url, packed.main3mf)) {
                    is CloudResult.Ok -> {}
                    is CloudResult.Err -> return@withContext r
                }

                // [I] Register uploaded S3 URL + MD5 on the project
                onStatus(AppStrings.get(R.string.cl_bambu_status_registering_job))
                when (
                    val r =
                        patchProject(
                            api = api,
                            token = token,
                            uid = uid,
                            projectId = project.projectId,
                            profileId = project.profileId,
                            md5Upper = md5Upper,
                            plateIdx = 1,
                            url = mainS3Url,
                        )
                ) {
                    is CloudResult.Ok -> {}
                    is CloudResult.Err -> return@withContext r
                }

                // [J] Dispatch cloud print task (`POST /v1/user-service/my/task`)
                onStatus(AppStrings.get(R.string.cl_bambu_status_starting_print_on, printer.name))
                val taskBody =
                    buildTaskBody(
                        deviceId = printer.id,
                        modelId = project.modelId,
                        profileId = project.profileId,
                        title = baseName,
                        slots = slots,
                        bedLeveling = bedLeveling,
                    )
                createTask(api, token, uid, taskBody)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Bambu cloud print failed", e)
                CloudResult.Err(e.message ?: AppStrings.get(R.string.cl_bambu_print_failed))
            } finally {
                if (packed.deleteMain) runCatching { packed.main3mf.delete() }
                if (packed.deleteConfig) runCatching { packed.config3mf.delete() }
            }
        }

    private data class ProjectInfo(
        val projectId: String,
        val modelId: String,
        val profileId: String,
        val uploadUrl: String,
        val uploadTicket: String,
    )

    private fun createProject(
        api: String,
        token: String,
        uid: String,
        name: String,
    ): CloudResult<ProjectInfo> {
        val body = JSONObject().put("name", name).toString()
        val req =
            Request
                .Builder()
                .url("$api/v1/iot-service/api/user/project")
                .post(body.toRequestBody(BambuCloudClient.JSON_MEDIA_TYPE))
                .apply { cloud.bblHeaders(token, uid).forEach { (k, v) -> header(k, v) } }
                .build()
        return http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) {
                return@use CloudResult.Err(
                    BambuCloudClient.extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_create_project_failed_http, resp.code)),
                )
            }
            val j = JSONObject(text)
            val pid = j.optString("project_id", "").trim()
            val mid = j.optString("model_id", "").trim()
            val prof = j.optString("profile_id", "").trim()
            val url = j.optString("upload_url", "").trim()
            val ticket = j.optString("upload_ticket", "").trim()
            if (pid.isBlank() || url.isBlank()) {
                return@use CloudResult.Err(AppStrings.get(R.string.cl_bambu_no_project_upload_url))
            }
            CloudResult.Ok(ProjectInfo(pid, mid, prof, url, ticket))
        }
    }

    /**
     * Streams [file] to a presigned S3 SigV2 URL via HTTP `PUT` with **no `Content-Type` header**
     * (Bambu's presigner signs an empty Content-Type; sending one triggers HTTP 403 `SignatureDoesNotMatch`).
     */
    private fun s3PutFile(
        url: String,
        file: File,
    ): CloudResult<Unit> {
        val rawBody =
            object : RequestBody() {
                override fun contentType(): MediaType? = null

                override fun contentLength(): Long = file.length()

                override fun writeTo(sink: BufferedSink) {
                    file.source().use { src -> sink.writeAll(src) }
                }
            }
        val req =
            Request
                .Builder()
                .url(url)
                .put(rawBody)
                .build()
        return http.newCall(req).execute().use { resp ->
            if (resp.code in 200..299) {
                CloudResult.Ok(Unit)
            } else {
                val errBody = resp.body?.string().orEmpty().take(200)
                CloudResult.Err(AppStrings.get(R.string.cl_bambu_upload_failed_http, resp.code) + if (errBody.isNotBlank()) ": $errBody" else "")
            }
        }
    }

    private fun notifyUpload(
        api: String,
        token: String,
        uid: String,
        ticket: String,
        originFileName: String,
    ): CloudResult<Unit> {
        val body =
            JSONObject()
                .put(
                    "upload",
                    JSONObject()
                        .put("origin_file_name", originFileName)
                        .put("ticket", ticket),
                ).toString()
        val req =
            Request
                .Builder()
                .url("$api/v1/iot-service/api/user/notification")
                .put(body.toRequestBody(BambuCloudClient.JSON_MEDIA_TYPE))
                .apply { cloud.bblHeaders(token, uid).forEach { (k, v) -> header(k, v) } }
                .build()
        return http.newCall(req).execute().use { resp ->
            if (resp.code in 200..299) {
                CloudResult.Ok(Unit)
            } else {
                val text = resp.body?.string().orEmpty()
                CloudResult.Err(
                    BambuCloudClient.extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_upload_notification_failed_http, resp.code)),
                )
            }
        }
    }

    private suspend fun pollUpload(
        api: String,
        token: String,
        uid: String,
        ticket: String,
    ): CloudResult<Unit> {
        val encoded = URLEncoder.encode(ticket, "UTF-8")
        val url = "$api/v1/iot-service/api/user/notification?action=upload&ticket=$encoded"
        repeat(20) {
            val req =
                Request
                    .Builder()
                    .url(url)
                    .get()
                    .apply { cloud.bblHeaders(token, uid, includeContentType = false).forEach { (k, v) -> header(k, v) } }
                    .build()
            val (code, text) =
                http.newCall(req).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
            if (code in 200..299) {
                val msg = runCatching { JSONObject(text).optString("message", "") }.getOrDefault("")
                if (msg.equals("success", ignoreCase = true)) return CloudResult.Ok(Unit)
                if (!msg.equals("running", ignoreCase = true) && msg.isNotBlank()) {
                    return CloudResult.Err(AppStrings.get(R.string.cl_bambu_upload_processing_failed, msg))
                }
            }
            delay(500L)
        }
        return CloudResult.Err(AppStrings.get(R.string.cl_bambu_upload_processing_timeout))
    }

    private fun getUploadUrl(
        api: String,
        token: String,
        uid: String,
        modelSlot: String,
    ): CloudResult<String> {
        val encoded = URLEncoder.encode(modelSlot, "UTF-8")
        val req =
            Request
                .Builder()
                .url("$api/v1/iot-service/api/user/upload?models=$encoded")
                .get()
                .apply { cloud.bblHeaders(token, uid, includeContentType = false).forEach { (k, v) -> header(k, v) } }
                .build()
        return http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) {
                return@use CloudResult.Err(
                    BambuCloudClient.extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_upload_slot_failed_http, resp.code)),
                )
            }
            val j = JSONObject(text)
            val urls = j.optJSONArray("urls")
            val first = urls?.optJSONObject(0)?.optString("url", "").orEmpty()
            if (first.isBlank()) {
                return@use CloudResult.Err(AppStrings.get(R.string.cl_bambu_no_file_upload_url))
            }
            CloudResult.Ok(first)
        }
    }

    private fun patchProject(
        api: String,
        token: String,
        uid: String,
        projectId: String,
        profileId: String,
        md5Upper: String,
        plateIdx: Int,
        url: String,
    ): CloudResult<Unit> {
        val body =
            JSONObject()
                .put("profile_id", profileId)
                .put(
                    "profile_print_3mf",
                    JSONArray().put(
                        JSONObject()
                            .put("md5", md5Upper)
                            .put("plate_idx", plateIdx.coerceAtLeast(1))
                            .put("url", url),
                    ),
                ).toString()
        val req =
            Request
                .Builder()
                .url("$api/v1/iot-service/api/user/project/$projectId")
                .patch(body.toRequestBody(BambuCloudClient.JSON_MEDIA_TYPE))
                .apply { cloud.bblHeaders(token, uid).forEach { (k, v) -> header(k, v) } }
                .build()
        return http.newCall(req).execute().use { resp ->
            if (resp.code in 200..299) {
                CloudResult.Ok(Unit)
            } else {
                val text = resp.body?.string().orEmpty()
                CloudResult.Err(
                    BambuCloudClient.extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_register_file_failed_http, resp.code)),
                )
            }
        }
    }

    private fun createTask(
        api: String,
        token: String,
        uid: String,
        taskBody: String,
    ): CloudResult<String> {
        val req =
            Request
                .Builder()
                .url("$api/v1/user-service/my/task")
                .post(taskBody.toRequestBody(BambuCloudClient.JSON_MEDIA_TYPE))
                .apply { cloud.bblHeaders(token, uid).forEach { (k, v) -> header(k, v) } }
                .build()
        return http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 403) {
                return@use CloudResult.Err(
                    AppStrings.get(R.string.cl_bambu_start_rejected_auth_control),
                )
            }
            if (resp.code !in 200..299) {
                return@use CloudResult.Err(
                    BambuCloudClient.extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_start_failed_http, resp.code)),
                )
            }
            val taskId =
                runCatching {
                    val j = JSONObject(text)
                    val idStr = j.optString("id", "").trim()
                    if (idStr.isNotBlank() && idStr != "0") idStr else j.optLong("id", 0L).toString()
                }.getOrDefault("0")
            CloudResult.Ok(taskId)
        }
    }

    companion object {
        private const val TAG = "BambuCloudPrint"

        internal data class BambuPackages(
            val main3mf: File,
            val config3mf: File,
            val deleteMain: Boolean,
            val deleteConfig: Boolean,
        )

        private const val CONTENT_TYPES_XML =
            """<?xml version="1.0" encoding="UTF-8"?>""" +
                """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
                """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
                """<Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>""" +
                """<Default Extension="gcode" ContentType="text/x.gcode"/>""" +
                """<Default Extension="config" ContentType="text/xml"/>""" +
                """<Default Extension="md5" ContentType="text/plain"/>""" +
                """</Types>"""

        private const val RELS_XML =
            """<?xml version="1.0" encoding="UTF-8"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>""" +
                """</Relationships>"""

        private const val MINIMAL_MODEL_XML =
            """<?xml version="1.0" encoding="UTF-8"?>""" +
                """<model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">""" +
                """<resources/><build/>""" +
                """</model>"""

        internal fun sanitizeBaseName(rawName: String): String =
            rawName
                .replace(Regex("""\.gcode\.3mf$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\.(gcode|gco|g|3mf)$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[^\w.\-()+ ]"""), "_")
                .trim()
                .take(60)
                .ifBlank { "SlicePilot_Print" }

        fun isAuthorizationControlError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            return message.contains("Authorization Control", ignoreCase = true) ||
                message.contains("Bambu Connect", ignoreCase = true) ||
                message.contains("HTTP 403", ignoreCase = true)
        }

        private fun escapeXmlAttr(raw: String): String =
            buildString(raw.length) {
                for (ch in raw) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        '"' -> append("&quot;")
                        '\'' -> append("&apos;")
                        else -> append(ch)
                    }
                }
            }

        private fun normalizeHexColor(raw: String?): String {
            val cleaned = raw.orEmpty().trim().removePrefix("#").uppercase(java.util.Locale.US)
            return when {
                cleaned.length == 6 && cleaned.all { it in "0123456789ABCDEF" } -> "#$cleaned"
                cleaned.length == 8 && cleaned.all { it in "0123456789ABCDEF" } -> "#${cleaned.take(6)}"
                else -> "#FFFFFF"
            }
        }

        private fun normalizeFilamentType(raw: String?): String =
            raw
                .orEmpty()
                .trim()
                .substringBefore(' ')
                .ifBlank { "PLA" }
                .take(16)

        internal fun buildSliceInfoXml(
            modelCode: String,
            nozzleDiameter: Float,
            estimatedSeconds: Int,
            estimatedGrams: Float,
            slots: List<PrintSlot> = emptyList(),
            filamentInfo: FilamentInfo? = null,
        ): String {
            val cleanModel = escapeXmlAttr(modelCode.ifBlank { "BL-P001" })
            val nozzleStr = "%.1f".format(java.util.Locale.US, nozzleDiameter.takeIf { it > 0f } ?: 0.4f)
            val totalGrams = estimatedGrams.coerceAtLeast(0f)
            val gramsStr = "%.2f".format(java.util.Locale.US, totalGrams)
            val predSec = estimatedSeconds.coerceAtLeast(0)
            val orderedSlots = slots.sortedBy { it.t }.distinctBy { it.t }
            return buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?>""")
                append("<config>")
                append("""<header><header_item key="X-BBL-Client-Type" value="slicer"/><header_item key="X-BBL-Client-Version" value="${BambuCloudClient.CLIENT_VERSION}"/></header>""")
                append("<plate>")
                append("""<metadata key="index" value="1"/>""")
                append("""<metadata key="printer_model_id" value="$cleanModel"/>""")
                append("""<metadata key="nozzle_diameters" value="$nozzleStr"/>""")
                append("""<metadata key="prediction" value="$predSec"/>""")
                append("""<metadata key="weight" value="$gramsStr"/>""")
                if (orderedSlots.isNotEmpty()) {
                    val perSlotStr = "%.2f".format(java.util.Locale.US, totalGrams / orderedSlots.size)
                    for (slot in orderedSlots) {
                        val tray =
                            filamentInfo?.trays?.firstOrNull {
                                it.canvasId == slot.canvasId && it.trayId == slot.trayId
                            }
                        val type = escapeXmlAttr(normalizeFilamentType(tray?.type?.ifBlank { tray.name } ?: filamentInfo?.name))
                        val color = normalizeHexColor(tray?.colorHex ?: filamentInfo?.colorHex)
                        append("""<filament id="${slot.t + 1}" type="$type" color="$color" used_m="0.00" used_g="$perSlotStr"/>""")
                    }
                } else {
                    val type = escapeXmlAttr(normalizeFilamentType(filamentInfo?.name))
                    val color = normalizeHexColor(filamentInfo?.colorHex)
                    append("""<filament id="1" type="$type" color="$color" used_m="0.00" used_g="$gramsStr"/>""")
                }
                append("</plate>")
                append("</config>")
            }
        }

        private fun writeGcode3mf(
            gcode: File,
            outFile: File,
            sliceInfo: String,
        ) {
            val gcodeMd5 = md5HexUpper(gcode)
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                writeZipText(zos, "[Content_Types].xml", CONTENT_TYPES_XML)
                writeZipText(zos, "_rels/.rels", RELS_XML)
                writeZipText(zos, "3D/3dmodel.model", MINIMAL_MODEL_XML)
                writeZipText(zos, "Metadata/slice_info.config", sliceInfo)
                zos.putNextEntry(ZipEntry("Metadata/plate_1.gcode"))
                gcode.inputStream().use { it.copyTo(zos, 64 * 1024) }
                zos.closeEntry()
                writeZipText(zos, "Metadata/plate_1.gcode.md5", gcodeMd5)
            }
        }

        /**
         * Exports a sliced `.gcode` (or passes through an existing `.3mf`) as a Bambu-formatted
         * `.gcode.3mf` ready for Bambu Connect or Bambu Studio.
         */
        fun exportGcode3mf(
            outDir: File,
            gcode: File,
            baseName: String,
            modelCode: String = "BL-P001",
            nozzleDiameter: Float = 0.4f,
            estimatedSeconds: Int = 0,
            estimatedGrams: Float = 0f,
            slots: List<PrintSlot> = emptyList(),
            filamentInfo: FilamentInfo? = null,
        ): File {
            outDir.mkdirs()
            val cleanBase = sanitizeBaseName(baseName)
            val target = File(outDir, "$cleanBase.gcode.3mf")
            if (gcode.name.endsWith(".3mf", ignoreCase = true)) {
                gcode.copyTo(target, overwrite = true)
                return target
            }
            val sliceInfo =
                buildSliceInfoXml(
                    modelCode = modelCode,
                    nozzleDiameter = nozzleDiameter,
                    estimatedSeconds = estimatedSeconds,
                    estimatedGrams = estimatedGrams,
                    slots = slots,
                    filamentInfo = filamentInfo,
                )
            writeGcode3mf(gcode, target, sliceInfo)
            return target
        }

        internal fun prepareBambuPackages(
            gcode: File,
            baseName: String,
            modelCode: String = "BL-P001",
            nozzleDiameter: Float = 0.4f,
            estimatedSeconds: Int = 0,
            estimatedGrams: Float = 0f,
            slots: List<PrintSlot> = emptyList(),
            filamentInfo: FilamentInfo? = null,
        ): BambuPackages {
            val dir = gcode.parentFile ?: File("/tmp")
            val sliceInfo =
                buildSliceInfoXml(
                    modelCode = modelCode,
                    nozzleDiameter = nozzleDiameter,
                    estimatedSeconds = estimatedSeconds,
                    estimatedGrams = estimatedGrams,
                    slots = slots,
                    filamentInfo = filamentInfo,
                )

            // Small config 3MF for step [B] (Project registration & Print History metadata)
            val configFile = File(dir, "${baseName}_cfg_${System.currentTimeMillis()}.3mf")
            ZipOutputStream(FileOutputStream(configFile)).use { zos ->
                writeZipText(zos, "[Content_Types].xml", CONTENT_TYPES_XML)
                writeZipText(zos, "_rels/.rels", RELS_XML)
                writeZipText(zos, "3D/3dmodel.model", MINIMAL_MODEL_XML)
                writeZipText(zos, "Metadata/slice_info.config", sliceInfo)
            }

            if (gcode.name.endsWith(".3mf", ignoreCase = true)) {
                return BambuPackages(
                    main3mf = gcode,
                    config3mf = configFile,
                    deleteMain = false,
                    deleteConfig = true,
                )
            }

            val mainFile = File(dir, "${baseName}_${System.currentTimeMillis()}.gcode.3mf")
            writeGcode3mf(gcode, mainFile, sliceInfo)
            return BambuPackages(
                main3mf = mainFile,
                config3mf = configFile,
                deleteMain = true,
                deleteConfig = true,
            )
        }

        private fun writeZipText(
            zos: ZipOutputStream,
            name: String,
            content: String,
        ) {
            zos.putNextEntry(ZipEntry(name))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        internal fun md5HexUpper(file: File): String {
            val md = MessageDigest.getInstance("MD5")
            file.inputStream().use { ins ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02X".format(it) }
        }

        /**
         * Builds the `POST /v1/user-service/my/task` request JSON matching Bambu Studio's wire
         * format (including camelCase `amsMapping2` with `{amsId: 255, slotId: 0}` for unset slots
         * and numeric `profileId`).
         */
        fun buildTaskBody(
            deviceId: String,
            modelId: String,
            profileId: String,
            title: String,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
        ): String {
            val useAms = slots.isNotEmpty()
            val body = JSONObject()
            body.put("amsDetailMapping", JSONArray())
            if (useAms) {
                val maxTool = (slots.maxOfOrNull { it.t } ?: 0) + 1
                val amsMapping = IntArray(maxTool) { -1 }
                val amsMapping2 =
                    MutableList(maxTool) {
                        JSONObject().put("amsId", 255).put("slotId", 0)
                    }
                for (s in slots) {
                    if (s.t in 0 until maxTool) {
                        amsMapping[s.t] = s.canvasId * 4 + s.trayId
                        amsMapping2[s.t] = JSONObject().put("amsId", s.canvasId).put("slotId", s.trayId)
                    }
                }
                val mapArr = JSONArray()
                amsMapping.forEach { mapArr.put(it) }
                val map2Arr = JSONArray()
                amsMapping2.forEach { map2Arr.put(it) }
                body.put("amsMapping", mapArr)
                body.put("amsMapping2", map2Arr)
            }
            body.put("autoBedLeveling", if (bedLeveling) 1 else 0)
            body.put("bedLeveling", bedLeveling)
            body.put("bedType", "auto")
            body.put("cfg", "0")
            body.put("cover", "")
            body.put("deviceId", deviceId)
            body.put("extrudeCaliFlag", 0)
            body.put("filamentSettingIds", JSONArray())
            body.put("flowCali", false)
            body.put("layerInspect", false)
            body.put("mode", "cloud_file")
            body.put("modelId", modelId)
            body.put("nozzleInfos", JSONArray())
            body.put("nozzleOffsetCali", 0)
            body.put("oriModelId", "")
            body.put("oriProfileId", 0)
            body.put("plateIndex", 1)
            val numericProfileId = profileId.trim().toLongOrNull() ?: 0L
            body.put("profileId", numericProfileId)
            body.put("sequence_id", "20001")
            body.put("timelapse", false)
            body.put("title", title)
            body.put("useAms", useAms)
            body.put("vibrationCali", false)
            return body.toString()
        }
    }
}
