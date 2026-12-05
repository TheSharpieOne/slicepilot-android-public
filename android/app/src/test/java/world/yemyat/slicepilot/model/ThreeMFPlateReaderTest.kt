package world.yemyat.slicepilot.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ThreeMFPlateReaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun writeZip(
        name: String,
        entries: Map<String, String>,
    ): File {
        val file = File(temp.root, name)
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }

    @Test
    fun readsMultiPlate3mfIncludingRepeatedObjectInstancesAndCustomNames() {
        val modelXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
              <resources/>
              <build>
                <item objectid="2" printable="1" />
                <item objectid="5" printable="1" />
                <item objectid="99" printable="0" />
                <item objectid="2" printable="1" />
                <item objectid="7" printable="1" />
              </build>
            </model>
            """.trimIndent()
        val settingsXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <config>
              <plate>
                <metadata key="plater_id" value="1"/>
                <metadata key="plater_name" value="Base"/>
                <model_instance>
                  <metadata key="object_id" value="2"/>
                  <metadata key="instance_id" value="0"/>
                </model_instance>
                <model_instance>
                  <metadata key="object_id" value="5"/>
                  <metadata key="instance_id" value="0"/>
                </model_instance>
              </plate>
              <plate>
                <metadata key="plater_id" value="2"/>
                <metadata key="plater_name" value=""/>
                <model_instance>
                  <metadata key="object_id" value="2"/>
                  <metadata key="instance_id" value="1"/>
                </model_instance>
                <model_instance>
                  <metadata key="object_id" value="7"/>
                  <metadata key="instance_id" value="0"/>
                </model_instance>
              </plate>
            </config>
            """.trimIndent()

        val file =
            writeZip(
                "multiplate.3mf",
                mapOf(
                    "3D/3dmodel.model" to modelXml,
                    "Metadata/model_settings.config" to settingsXml,
                ),
            )

        // Printable items in order: [obj2#0 -> 0, obj5#0 -> 1, obj2#1 -> 2, obj7#0 -> 3]
        val plates = ThreeMFPlateReader.read(file, expectedPartCount = 4)
        assertEquals(2, plates.size)
        assertEquals(1, plates[0].id)
        assertEquals("Base", plates[0].name)
        assertEquals(setOf(0, 1), plates[0].partIndices)
        assertEquals(2, plates[1].id)
        assertEquals("Plate 2", plates[1].name)
        assertEquals(setOf(2, 3), plates[1].partIndices)
    }

    @Test
    fun returnsEmptyForSinglePlateOrMissingConfig() {
        val modelXml =
            """
            <model><build><item objectid="1"/><item objectid="2"/></build></model>
            """.trimIndent()
        val singlePlateXml =
            """
            <config>
              <plate>
                <metadata key="plater_id" value="1"/>
                <model_instance><metadata key="object_id" value="1"/><metadata key="instance_id" value="0"/></model_instance>
                <model_instance><metadata key="object_id" value="2"/><metadata key="instance_id" value="0"/></model_instance>
              </plate>
            </config>
            """.trimIndent()

        val single =
            writeZip(
                "single.3mf",
                mapOf("3D/3dmodel.model" to modelXml, "Metadata/model_settings.config" to singlePlateXml),
            )
        val noConfig = writeZip("plain.3mf", mapOf("3D/3dmodel.model" to modelXml))

        assertTrue(ThreeMFPlateReader.read(single, expectedPartCount = 2).isEmpty())
        assertTrue(ThreeMFPlateReader.read(noConfig, expectedPartCount = 2).isEmpty())
    }

    @Test
    fun centerPartsOnPlateShiftsSecondPlateToOriginWhilePreservingRelativeOffsets() {
        // Plate 1 parts near x=100; Plate 2 parts near x=400 (20mm apart in X)
        val p0 = MeshPart("p1_a", 0, 0, 0, 0, minX = 90f, minY = 90f, minZ = 0f, maxX = 110f, maxY = 110f, maxZ = 10f)
        val p1 = MeshPart("p2_a", 0, 0, 0, 0, minX = 380f, minY = 100f, minZ = 0f, maxX = 400f, maxY = 120f, maxZ = 10f)
        val p2 = MeshPart("p2_b", 0, 0, 0, 0, minX = 420f, minY = 100f, minZ = 0f, maxX = 440f, maxY = 120f, maxZ = 10f)

        val poses =
            PartPlacement.centerPartsOnPlate(
                parts = listOf(p0, p1, p2),
                includedIndices = setOf(1, 2),
                plateW = 256f,
                plateH = 256f,
            )

        // Plate 2 spans x=380..440 (center 410), y=100..120 (center 110)
        // p1 center is (390, 110) -> offset (-20, 0); p2 center is (430, 110) -> offset (+20, 0)
        assertEquals(-20f, poses[1].offsetX, 0.01f)
        assertEquals(0f, poses[1].offsetY, 0.01f)
        assertEquals(20f, poses[2].offsetX, 0.01f)
        assertEquals(0f, poses[2].offsetY, 0.01f)
    }

    @Test
    fun visiblePlateFramingIgnoresOffPlateMultiPlateSpan() {
        // Multi-plate 3MF whose authored global bbox spans 1000mm in X across 4 plates,
        // while Plate 1 itself is only 60x40x20mm centered on a 256x256mm bed.
        val p1 = MeshPart("p1", 0, 0, 0, 0, minX = 90f, minY = 100f, minZ = 0f, maxX = 150f, maxY = 140f, maxZ = 20f)
        val p4 = MeshPart("p4", 0, 0, 0, 0, minX = 1020f, minY = 100f, minZ = 0f, maxX = 1090f, maxY = 150f, maxZ = 20f)
        val mesh =
            MeshData(
                positions = FloatArray(0),
                normals = FloatArray(0),
                indices = IntArray(0),
                minX = 90f,
                minY = 100f,
                minZ = 0f,
                maxX = 1090f,
                maxY = 150f,
                maxZ = 20f,
                parts = listOf(p1, p4),
            )
        val poses = PartPlacement.centerPartsOnPlate(mesh.parts, includedIndices = setOf(0), plateW = 256f, plateH = 256f)
        val (centerZ, fitRadius) =
            PartPlacement.visiblePlateFraming(
                mesh = mesh,
                poses = poses,
                skipped = setOf(1),
                bedHalfX = 128f,
                bedHalfY = 128f,
            )

        // Should frame tightly to the 128mm bed half-size, NOT 500*sqrt(2) = 707mm!
        assertEquals(10f, centerZ, 0.01f)
        assertEquals(128f, fitRadius, 0.01f)
        val slicingRadius = PartPlacement.visiblePartsRadius(mesh, poses, skipped = setOf(1))
        assertTrue("Expected slicing radius ~37mm instead of raw >500mm, got $slicingRadius", slicingRadius < 50f)
    }
}
