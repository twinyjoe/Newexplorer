package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FormatsTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun file(name: String, text: String) = File(temporary.root, name).apply { writeText(text) }

    @Test fun textKeepsItsFormat() {
        val windows = "a\r\nb\r\n".toByteArray()
        assertArrayEquals(windows, TextFile.decode(windows)!!.let { it.encode(it.text) })
        val marked = byteArrayOf(-17, -69, -65) + "é\n".toByteArray()
        assertArrayEquals(marked, TextFile.decode(marked)!!.let { it.encode(it.text) })
        val wide = byteArrayOf(-1, -2) + "é\r\n".toByteArray(Charsets.UTF_16LE)
        assertEquals("é\n", TextFile.decode(wide)!!.text)
        assertArrayEquals(wide, TextFile.decode(wide)!!.let { it.encode(it.text) })
        val old = byteArrayOf('c'.code.toByte(), 0xE9.toByte())
        assertEquals("cé", TextFile.decode(old)!!.text)
        assertThrows(ExplorerError::class.java) { TextFile.decode(old)!!.encode("中") }
        assertNull(TextFile.decode(byteArrayOf(1, 0, 2)))
        assertEquals("a", TextFile.decode("aé".toByteArray().copyOf(2), cut = true)!!.text)
    }

    @Test fun savingAnEditChecksTheFile() {
        val a = temporary.local("a")
        a.put("/x.txt", "old".toByteArray())
        val transfer = Transfer(Journal(File(temporary.root, "j")), Meter(), ::never)
        val revision = a.revision("/x.txt")!!
        transfer.save("new".toByteArray(), a, "/x.txt", revision)
        assertEquals("new", String(a.get("/x.txt")))
        assertThrows(ExplorerError::class.java) { transfer.save("newer".toByteArray(), a, "/x.txt", revision) }
        assertEquals("new", String(a.get("/x.txt")))
        assertEquals(listOf("x.txt"), a.names())
    }

    @Test fun markdown() {
        fun run(text: String) = MarkdownBlock.Run(text)
        val blocks = Markdown.parse(
            "# Title #\nA **bold** and *slanted* `a*b`\nline, [here](https://x.y \"t\") 2*3*4 snake_case_name\n\n- one\n  more\n  - [x] two\n3) three\n> said\n> so\n\n" +
                "```kt\n# no\n```\n---\n| a | b |\n|---|:-:|\n| 1 \\| 2 | **c** |\n",
        )
        assertEquals(MarkdownBlock.Heading(1, listOf(run("Title"))), blocks[0])
        val words = (blocks[1] as MarkdownBlock.Paragraph).text
        assertEquals(listOf(MarkdownBlock.Run("bold", bold = true)), words.filter { it.bold })
        assertEquals("a*b", words.single { it.code }.text)
        assertEquals("https://x.y", words.single { it.link != null }.link)
        assertTrue(words.last().text.contains("snake_case_name"))
        assertEquals(MarkdownBlock.Item(0, "•", listOf(run("one\nmore"))), blocks[2])
        assertEquals(MarkdownBlock.Item(1, "☑", listOf(run("two"))), blocks[3])
        assertEquals(MarkdownBlock.Item(0, "3.", listOf(run("three"))), blocks[4])
        assertEquals(MarkdownBlock.Quote(listOf(run("said\nso"))), blocks[5])
        assertEquals(MarkdownBlock.Code("# no"), blocks[6])
        assertEquals(MarkdownBlock.Rule, blocks[7])
        assertEquals("1 | 2", (blocks[8] as MarkdownBlock.Table).rows[1][0].single().text)
        // The repository's own texts, as a trial with real files.
        for (name in listOf("README.md", "HANDOVER.md", "CHANGELOG.md")) assertTrue(Markdown.parse(File(repository, name).readText()).size > 20)
    }

    @Test fun stl() {
        val gauge = MeshFiles.read(File(repository, "Tests/HoleGauge.stl"))
        assertTrue(gauge.triangles > 100)
        val text = file("a.stl", "solid x\nfacet normal 0 0 1\nouter loop\nvertex 0 0 0\nvertex 10 0 0\n vertex 0 2e1 5\nendloop\nendfacet\nendsolid")
        assertArrayEquals(floatArrayOf(10f, 20f, 5f), MeshFiles.read(text).size, 0f)
        assertThrows(ExplorerError::class.java) { MeshFiles.read(file("b.stl", "solid\nvertex 1 2 3")) }
        assertThrows(ExplorerError::class.java) { MeshFiles.read(file("c.stl", "")) }
    }

    @Test fun obj() {
        val cube = file("a.obj", "v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf 1/1/1 2/2 3 4\nf -4 -3 -2\n")
        assertEquals(3, MeshFiles.read(cube).triangles)
        assertThrows(ExplorerError::class.java) { MeshFiles.read(file("b.obj", "v 0 0 0\nf 1 2 3")) }
    }

    @Test fun threeMf() {
        val file = File(temporary.root, "a.3mf")
        fun mesh(id: Int) = "<object id=\"$id\"><mesh><vertices><vertex x=\"0\" y=\"0\" z=\"0\"/><vertex x=\"1\" y=\"0\" z=\"0\"/><vertex x=\"0\" y=\"2\" z=\"0\"/></vertices>" +
            "<triangles><triangle v1=\"0\" v2=\"1\" v3=\"2\"/></triangles></mesh></object>"
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("3D/3dmodel.model"))
            zip.write(
                ("<model xmlns=\"m\" xmlns:p=\"p\"><resources><object id=\"9\"><components>" +
                    "<component p:path=\"/3D/part.model\" objectid=\"1\" transform=\"1 0 0 0 1 0 0 0 1 10 0 0\"/></components></object></resources>" +
                    "<build><item objectid=\"9\" transform=\"0 1 0 -1 0 0 0 0 1 0 0 5\"/></build></model>").toByteArray(),
            )
            zip.putNextEntry(ZipEntry("3D/part.model"))
            zip.write("<model><resources>${mesh(1)}${mesh(2)}</resources></model>".toByteArray())
        }
        val mesh = MeshFiles.read(file)
        // Moved by 10 along x, then turned a quarter around z and lifted by 5.
        assertArrayEquals(floatArrayOf(-2f, 10f, 5f, 0f, 11f, 5f), mesh.bounds, 1e-5f)
    }

    @Test fun gcodeOfAPrinter() {
        val path = GCode.parse(
            ("; generated by TestSlicer\n; estimated printing time (normal mode) = 1h 2m\nG90\nM82\nG28\nG92 E0\nG1 Z0.2 F600\nG0 X10 Y10\nG1 X20 Y10 E1\nG1 X20 Y20 E2\n" +
                "G1 E1\nG1 Z0.6\nG0 X0 Y0\nG1 Z0.4\nG1 E2\nG1 X5 Y0 E3 ; wall\nG1 X5 Y5 E4\n").byteInputStream(),
        )
        assertEquals(listOf(0.2f, 0.4f), path.layers.map { it.z })
        assertEquals(listOf(2, 4), path.layers.map { it.linesEnd })
        assertEquals("1h 2m", path.notes["Time"])
        assertArrayEquals(floatArrayOf(10f, 10f, 0.2f, 20f, 10f, 0.2f), path.lines.copyOf(6), 1e-6f)
    }

    @Test fun gcodeOfAMill() {
        val path = GCode.parse("%\n(G1 X99)\nG21 G90\nG0 X0 Y0 Z5\nG1 Z-1 F100\nX10\nG2 X20 Y0 I5 J0\nG03 X10 Y0 R5\nM30".byteInputStream())
        assertEquals(1, path.layers.size)
        assertEquals(20f, path.lines.filterIndexed { i, _ -> i % 3 == 0 }.max(), 1e-4f)
        // The first arc goes over the top and the second one under it, back to the start.
        val y = path.lines.filterIndexed { i, _ -> i % 3 == 1 }
        assertEquals(5f, y.max(), 0.1f)
        assertThrows(ExplorerError::class.java) { GCode.parse("hello".byteInputStream()) }
    }

    @Test fun dxfOfTheRepository() {
        for (name in listOf("plan.dxf", "pyramid.dxf")) {
            val drawing = Dxf.read(File(repository, "Scripts/fixtures/$name"))
            assertTrue(name, drawing.shapes.isNotEmpty())
            assertTrue(name, drawing.bounds[2] > drawing.bounds[0])
        }
    }

    private fun dxf(vararg pairs: Any): Drawing {
        val all = listOf(0, "SECTION", 2, "BLOCKS", 0, "BLOCK", 2, "B", 10, 1, 20, 0, 0, "LINE", 8, "0", 62, 0, 10, 1, 20, 0, 11, 2, 21, 0, 0, "ENDBLK", 0, "ENDSEC", 0, "SECTION", 2, "ENTITIES") +
            pairs + listOf(0, "ENDSEC", 0, "EOF")
        return Dxf.parse(all.chunked(2).joinToString("\n") { "${it[0]}\n${it[1]}" }.toByteArray())
    }

    @Test fun dxfShapes() {
        val insert = dxf(0, "INSERT", 2, "b", 8, "L", 62, 1, 10, 5, 20, 5, 41, 2, 42, 2, 50, 90)
        assertArrayEquals(floatArrayOf(5f, 5f, 5f, 7f), insert.shapes[0].points, 1e-5f)
        assertEquals(0xFF0000, insert.shapes[0].color)
        assertEquals("L", insert.shapes[0].layer)
        val half = dxf(0, "LWPOLYLINE", 90, 2, 10, 0, 20, 0, 42, 1, 10, 2, 20, 0).bounds
        assertArrayEquals(floatArrayOf(0f, -1f, 2f, 0f), half, 1e-3f)
        val arc = dxf(0, "ARC", 10, 0, 20, 0, 40, 1, 50, 270, 51, 90).bounds
        assertArrayEquals(floatArrayOf(0f, -1f, 1f, 1f), arc, 1e-3f)
        val spline = dxf(0, "SPLINE", 71, 2, 40, 0, 40, 0, 40, 0, 40, 1, 40, 1, 40, 1, 10, 0, 20, 0, 10, 1, 20, 2, 10, 2, 20, 0)
        assertEquals(1f, spline.bounds[3], 1e-3f)
        assertThrows(ExplorerError::class.java) { Dxf.parse("hello\nworld".toByteArray()) }
        assertEquals("Ø5 ±1\n1/2 {a}", Dxf.plain("{\\fArial|b0;%%c5 %%p1}\\P\\S1#2; \\{a\\}"))
        assertEquals(listOf(0xFF0000, 0xFF7F7F, 0xCC0000), listOf(10, 11, 12).map { Dxf.aci(it) }.map { if (it == 0xFF8080) 0xFF7F7F else it })
        assertEquals(0x00FF00, Dxf.aci(90))
        assertEquals(0x0000FF, Dxf.aci(170))
    }
}
