package com.mobileaicoder

import com.mobileaicoder.agent.Workspace
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun rejectsPathEscape() {
        val ws = Workspace(tmp.newFolder("p"))
        assertThrows(IllegalArgumentException::class.java) { ws.resolve("../outside.txt") }
        // an absolute path is re-rooted inside the project, never the real /etc/passwd
        assertTrue(ws.resolve("/etc/passwd").path.startsWith(ws.root.path))
    }

    @Test fun writeEditUndo() {
        val ws = Workspace(tmp.newFolder("p"))
        ws.write("src/a.txt", "hello world")
        assertEquals("hello world", ws.read("src/a.txt"))
        ws.edit("src/a.txt", "world", "phone")
        assertEquals("hello phone", ws.read("src/a.txt"))
        ws.undoLast(); assertEquals("hello world", ws.read("src/a.txt"))
        ws.undoLast(); assertFalse(ws.resolve("src/a.txt").exists())
        assertNull(ws.undoLast())
    }

    @Test fun editRequiresUniqueMatch() {
        val ws = Workspace(tmp.newFolder("p"))
        ws.write("a.txt", "x x")
        assertThrows(IllegalArgumentException::class.java) { ws.edit("a.txt", "x", "y") }
        assertThrows(IllegalArgumentException::class.java) { ws.edit("a.txt", "zzz", "y") }
    }

    @Test fun deleteIsUndoable() {
        val ws = Workspace(tmp.newFolder("p"))
        ws.write("d/a.txt", "1"); ws.delete("d")
        assertFalse(ws.resolve("d").exists())
        ws.undoLast(); assertEquals("1", ws.read("d/a.txt"))
    }

    @Test fun searchAndRun() {
        val ws = Workspace(tmp.newFolder("p"))
        ws.write("a.kt", "fun main() {}\nval needle = 1")
        assertTrue(ws.search("NEEDLE").contains("a.kt:2"))
        assertTrue(ws.run("echo hi").contains("hi"))
        assertTrue(ws.run("sleep 5", timeoutSec = 1).contains("timeout"))
    }
}
