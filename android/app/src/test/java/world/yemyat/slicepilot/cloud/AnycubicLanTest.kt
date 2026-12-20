package world.yemyat.slicepilot.cloud

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/** Anycubic LAN Mode protocol pieces that the Kobra X report (POSIX 61 on iOS) traced back to. */
class AnycubicLanTest {
    private val info = JSONObject()
        .put("token", "0123456789abcdefFEDCBA9876543210")
        .put("ctrlInfoUrl", "http://192.168.1.50:18910/ctrl")
        .put("ctrlType", "lan")
        .put("modelId", "20030")
        .put("cn", "CN-SERIAL-1")
        .put("modelName", "Anycubic Kobra X")
        .put("deviceName", "Workshop")

    private val dec = JSONObject()
        .put("broker", "mqtts://192.168.1.50:9884")
        .put("username", "user")
        .put("password", "pass")
        .put("deviceId", "dev-abc")
        .put("modeId", "20030")
        .put("devicecrt", "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----")
        .put("devicepk", pem("PRIVATE" + " KEY", byteArrayOf(0)))

    @Test
    fun credentialsUseBrokerPortAndDecryptedDeviceId() {
        val cr = LanPrintMonitorAnycubic.credentialsFrom("192.168.1.50", 18910, info, dec)
        assertEquals(9884, cr.mqttPort)
        assertEquals("dev-abc", cr.deviceId)
        assertEquals("20030", cr.modelId)
        assertEquals("CN-SERIAL-1", cr.serial)
        assertTrue(cr.isKobraX)
        assertTrue(cr.deviceCertPem!!.contains("BEGIN CERTIFICATE"))
        assertEquals(
            "anycubic/anycubicCloud/v1/printer/public/20030/dev-abc/#",
            LanPrintMonitorAnycubic.subscribeTopic(cr),
        )
        assertEquals(
            "anycubic/anycubicCloud/v1/web/printer/20030/dev-abc/tempature",
            LanPrintMonitorAnycubic.publishTopic(cr, "web", "tempature"),
        )
    }

    @Test
    fun brokerPortParsing() {
        assertEquals(9883, LanPrintMonitorAnycubic.brokerPort("mqtts://10.0.0.2:9883"))
        assertEquals(1883, LanPrintMonitorAnycubic.brokerPort(" mqtt://printer.local:1883 "))
        assertNull(LanPrintMonitorAnycubic.brokerPort("mqtts://10.0.0.2"))
        assertNull(LanPrintMonitorAnycubic.brokerPort(""))
        // No broker field: default port.
        val cr = LanPrintMonitorAnycubic.credentialsFrom("h", 18910, info, JSONObject().put("deviceId", "d"))
        assertEquals(LanPrintMonitorAnycubic.DEFAULT_MQTT_PORT, cr.mqttPort)
    }

    @Test
    fun rewriteHostKeepsPortPathAndQuery() {
        assertEquals(
            "http://192.168.1.50:18910/gcode_upload?s=tok",
            LanPrintMonitorAnycubic.rewriteHost("http://127.0.0.1:18910/gcode_upload?s=tok", "192.168.1.50"),
        )
        assertEquals(
            "http://10.0.0.9:18088/live/abc",
            LanPrintMonitorAnycubic.rewriteHost("http://localhost:18088/live/abc", "10.0.0.9"),
        )
    }

    @Test
    fun statusStates() {
        val connecting = PrintStatus(state = PrintJobState.CONNECTING)
        val idle = LanPrintMonitorAnycubic.mergeAnycubicStatus(connecting, "info", JSONObject().put("state", "free"))
        assertEquals(PrintJobState.IDLE, idle.state)

        // `busy` with a project is a print; a preparation phase keeps progress untouched.
        val heating = LanPrintMonitorAnycubic.mergeAnycubicStatus(
            idle,
            "print",
            JSONObject().put("project", JSONObject().put("state", "hotbed_heating").put("progress", 77).put("filename", "/a/b.gcode")),
        )
        assertEquals(PrintJobState.PRINTING, heating.state)
        assertEquals(0, heating.progress)
        assertEquals("b.gcode", heating.filename)

        val temps = LanPrintMonitorAnycubic.mergeAnycubicStatus(
            heating,
            "tempature",
            JSONObject().put("curr_nozzle_temp", 180.5).put("target_nozzle_temp", 220).put("curr_hotbed_temp", 55).put("target_hotbed_temp", 60),
        )
        assertEquals(180.5f, temps.nozzleTemp, 0.01f)
        assertEquals(60f, temps.bedTarget, 0.01f)

        // `stoped` with an error code (10111: bad filepath) is an error, not a user stop.
        val refused = LanPrintMonitorAnycubic.mergeAnycubicStatus(idle, "print", JSONObject().put("state", "stoped"), code = 10111)
        assertEquals(PrintJobState.ERROR, refused.state)
        val stopped = LanPrintMonitorAnycubic.mergeAnycubicStatus(idle, "print", JSONObject().put("state", "stoped"), code = 200)
        assertEquals(PrintJobState.STOPPED, stopped.state)
    }

    @Test
    fun printStartPayloadMatchesKobracontrol() {
        val cr = LanPrintMonitorAnycubic.credentialsFrom("192.168.1.50", 18910, info, dec)
        val d = LanPrintMonitorAnycubic.printStartData(
            cr, "part.gcode", "md5", 1234, listOf(PrintSlot(0, 0, 1), PrintSlot(1, -1, 0)), bedLeveling = true,
        )
        assertEquals("-1", d.getString("taskid"))
        assertEquals("/", d.getString("filepath"))
        assertEquals(1, d.getInt("project_type"))
        assertEquals(1, d.getJSONObject("task_settings").getInt("auto_leveling"))
        val map = d.getJSONObject("ams_settings").getJSONArray("ams_box_mapping")
        // Head hub present -> ACE box 0 slot 1 is index 4 + 1.
        assertEquals(5, map.getJSONObject(0).getInt("ams_index"))
        assertEquals(0, map.getJSONObject(1).getInt("ams_index"))
        assertEquals(4, map.getJSONObject(0).getJSONArray("paint_color").length())
        assertEquals(1, LanPrintMonitorAnycubic.amsIndex(0, 1, hubPresent = false))
    }

    @Test
    fun printStartReplyAndUploadUrlAreNoted() {
        val up = AtomicReference<String?>(null)
        val reply = AtomicReference<LanPrintMonitorAnycubic.PrintStartReply?>(null)
        LanPrintMonitorAnycubic.notePrintJobMessage(
            JSONObject().put("type", "info").put("data", JSONObject().put("urls", JSONObject().put("fileUploadurl", "http://x:18910/gcode_upload?s=t"))),
            up,
            reply,
        )
        assertEquals("http://x:18910/gcode_upload?s=t", up.get())
        assertNull(reply.get())
        LanPrintMonitorAnycubic.notePrintJobMessage(
            JSONObject().put("type", "print").put("action", "start").put("code", 10111).put("state", "stoped"),
            up,
            reply,
        )
        assertEquals(10111, reply.get()!!.code)
    }

    @Test
    fun discoveryRejectsNonLanInfo() {
        assertEquals("CN-SERIAL-1", LanPrintMonitorAnycubic.discoveredPrinter("192.168.1.50", info)!!.serial)
        assertNull(LanPrintMonitorAnycubic.discoveredPrinter("h", JSONObject(info.toString()).put("ctrlType", "cloud")))
    }

    // ---- PEM client identity ----

    private fun pem(label: String, der: ByteArray) =
        "-----BEGIN $label-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $label-----\n"

    /** PKCS#8 `PrivateKeyInfo` -> the inner OCTET STRING (PKCS#1 for RSA, SEC1 for EC). */
    private fun innerKey(pkcs8: ByteArray): ByteArray {
        val outer = PemClientKeys.readTlv(pkcs8, 0)
        val version = PemClientKeys.readTlv(pkcs8, outer.contentStart)
        val alg = PemClientKeys.readTlv(pkcs8, version.end)
        val oct = PemClientKeys.readTlv(pkcs8, alg.end)
        return pkcs8.copyOfRange(oct.contentStart, oct.end)
    }

    @Test
    fun pemKeysInEveryEncodingLoad() {
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

        for ((label, der) in listOf("PRIVATE KEY" to rsa.private.encoded, "RSA PRIVATE KEY" to innerKey(rsa.private.encoded))) {
            val k = PemClientKeys.privateKey(pem(label, der), rsa.public)
            assertArrayEquals(label, rsa.private.encoded, k.encoded)
        }
        for ((label, der) in listOf("PRIVATE KEY" to ec.private.encoded, "EC PRIVATE KEY" to innerKey(ec.private.encoded))) {
            val k = PemClientKeys.privateKey(pem(label, der), ec.public)
            assertEquals(label, "EC", k.algorithm)
            assertEquals(label, (ec.private as java.security.interfaces.ECPrivateKey).s, (k as java.security.interfaces.ECPrivateKey).s)
        }
        // Escaped newlines (as some JSON encoders send them) still parse.
        assertFalse(PemClientKeys.pemBlocks(pem("PRIVATE KEY", rsa.private.encoded).replace("\n", "\\n")).isEmpty())
    }
}
