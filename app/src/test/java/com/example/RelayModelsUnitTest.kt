package com.example

import com.example.data.model.ConnectionState
import com.example.data.model.ProcessChainNodeDto
import com.example.data.model.RunnerEntryDto
import com.example.data.model.StopSource
import com.example.data.model.TargetAddress
import com.example.data.model.isAllowedScriptExtension
import com.example.data.model.normalizeBaseUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayModelsUnitTest {

    @Test
    fun allowedScriptExtensions_acceptsCrossPlatformScriptsOnly() {
        assertTrue(isAllowedScriptExtension("worker.py"))
        assertTrue(isAllowedScriptExtension("BACKUP.SH"))
        assertTrue(isAllowedScriptExtension("deploy.bash"))
        assertTrue(isAllowedScriptExtension("env.zsh"))
        assertTrue(isAllowedScriptExtension("sync.fish"))
        assertTrue(isAllowedScriptExtension("service.ps1"))
        assertTrue(isAllowedScriptExtension("BUILD.BAT"))
        assertTrue(isAllowedScriptExtension("run.cmd"))
        assertFalse(isAllowedScriptExtension("notes.txt"))
        assertFalse(isAllowedScriptExtension("run.js"))
        assertFalse(isAllowedScriptExtension("binary.exe"))
        assertFalse(isAllowedScriptExtension("noext"))
    }

    @Test
    fun normalizeBaseUrl_addsHttpAndTrimsTrailingSlash() {
        assertEquals("http://192.168.1.42:8765", normalizeBaseUrl("192.168.1.42:8765/"))
        assertEquals("http://100.88.12.5:8765", normalizeBaseUrl("  http://100.88.12.5:8765/// "))
        assertEquals("https://pc.tail.ts.net", normalizeBaseUrl("https://pc.tail.ts.net/"))
        assertEquals("", normalizeBaseUrl("   "))
    }

    @Test
    fun networkBadge_detectsTailscaleLanAndLocal() {
        assertEquals("Tailscale", TargetAddress("1", "", "100.90.12.34:8765").networkBadge)
        assertEquals("Tailscale", TargetAddress("2", "", "http://home.tail1234.ts.net:8765").networkBadge)
        assertEquals("Local", TargetAddress("3", "", "http://127.0.0.1:8765").networkBadge)
        assertEquals("LAN", TargetAddress("4", "", "http://192.168.1.50:8765").networkBadge)
        assertEquals("Home Wi-Fi", TargetAddress("5", "Home Wi-Fi", "http://192.168.1.50:8765").networkBadge)
    }

    @Test
    fun ruleOneEnums_parseSafely() {
        assertEquals(ConnectionState.ACTIVE, ConnectionState.fromRaw(null))
        assertEquals(ConnectionState.SOFT_OFF, ConnectionState.fromRaw("SOFT_OFF"))
        assertEquals(ConnectionState.HARD_OFF, ConnectionState.fromRaw("hard_off"))
        assertEquals(StopSource.LOCAL, StopSource.fromRaw("local"))
        assertEquals(StopSource.PHONE, StopSource.fromRaw("phone"))
        assertEquals(StopSource.NONE, StopSource.fromRaw("unknown"))
    }

    @Test
    fun processChainDto_mapsTreeAndOrphanState() {
        val dto = RunnerEntryDto(
            id = "e1",
            name = "Chain job",
            category = "command",
            status = "stopped",
            pid = null,
            childPids = listOf(222),
            orphanedChildrenCount = 1,
            processChain = listOf(
                ProcessChainNodeDto(pid = 111, ppid = 1, name = "sh", depth = 0, alive = false, orphaned = false),
                ProcessChainNodeDto(pid = 222, ppid = 111, name = "sleep", cmdline = "sleep 30", depth = 1, alive = true, orphaned = true),
            ),
        )
        val entry = dto.toDomain()
        assertFalse(entry.isRunning)
        assertTrue(entry.hasActiveChain)
        assertEquals(1, entry.activeChildrenCount)
        assertEquals(1, entry.orphanedChildrenCount)
        assertEquals(2, entry.processChain.size)
        assertTrue(entry.processChain[1].orphaned)
    }
}
