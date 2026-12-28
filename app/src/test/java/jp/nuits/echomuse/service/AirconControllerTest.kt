package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.SavedPairing
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

class AirconControllerTest {

    private fun hexToBytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun expectFailure(block: () -> Unit): CommandFailure {
        try {
            block()
        } catch (e: CommandFailure) {
            return e
        }
        fail("Expected CommandFailure")
        throw AssertionError()
    }

    private class FakeAirconTransport(var status: AirconStatus) : AirconTransport {
        var lastPower: Boolean? = null
        var lastMode: AirconMode? = null
        var lastTemp: Int? = null
        var lastFan: AirconFanSpeed? = null
        var shouldFail: Boolean = false

        override fun fetchStatus(): AirconStatus {
            if (shouldFail) throw RuntimeException("timeout")
            return status
        }

        override fun setState(
            power: Boolean?,
            mode: AirconMode?,
            temperature: Int?,
            fanSpeed: AirconFanSpeed?,
        ): AirconStatus {
            if (shouldFail) throw RuntimeException("timeout")
            lastPower = power
            lastMode = mode
            lastTemp = temperature
            lastFan = fanSpeed
            status = status.copy(
                powerOn = power ?: status.powerOn,
                mode = mode ?: status.mode,
                setTemperature = temperature ?: status.setTemperature,
                fanSpeed = fanSpeed ?: status.fanSpeed,
            )
            return status
        }
    }

    @Test
    fun `codec decodes real Panasonic Eolia node profile and aircon status responses`() {
        val nodeResp = EchonetLiteCodec.parseResponse(
            hexToBytes("108100010ef00105ff017201d60401013001"),
        )
        assertNotNull(nodeResp)
        assertEquals(0x0001, nodeResp!!.tid)
        assertEquals(EchonetLiteCodec.DEOJ_NODE_PROFILE, nodeResp.seoj)
        assertTrue(EchonetLiteCodec.parseNodeHasAircon(nodeResp))

        val acResp = EchonetLiteCodec.parseResponse(
            hexToBytes("1081000201300105ff017204800130b00143b30115bb0117"),
        )
        assertNotNull(acResp)
        val status = EchonetLiteCodec.parseAirconStatus(acResp!!)
        assertNotNull(status)
        assertTrue(status!!.powerOn)
        assertEquals(AirconMode.HEAT, status.mode)
        assertEquals(21, status.setTemperature)
        assertEquals(23, status.roomTemperature)
        assertNull(status.outdoorTemperature)
        assertNull(status.fanSpeed)
    }

    @Test
    fun `codec decodes negative outdoor temperature and ignores invalid markers`() {
        val resp = EchonetLiteCodec.parseResponse(
            hexToBytes("1081000501300105ff017206800131b00142b301fdbb017fbe01fda00134"),
        )
        assertNotNull(resp)
        val status = EchonetLiteCodec.parseAirconStatus(resp!!)
        assertNotNull(status)
        assertFalse(status!!.powerOn)
        assertEquals(AirconMode.COOL, status.mode)
        assertNull(status.setTemperature) // 0xFD undefined marker
        assertNull(status.roomTemperature) // 0x7F overflow marker
        assertEquals(-3, status.outdoorTemperature) // 0xFD signed byte = -3
        assertEquals(AirconFanSpeed.MEDIUM, status.fanSpeed)
    }

    @Test
    fun `codec builds valid Get and SetC packets`() {
        val getPkt = EchonetLiteCodec.buildGetPacket(
            tid = 0x0002,
            deoj = EchonetLiteCodec.DEOJ_AIRCON,
            epcs = listOf(0x80, 0xB0, 0xB3, 0xBB),
        )
        assertArrayEquals(
            hexToBytes("1081000205ff0101300162048000b000b300bb00"),
            getPkt,
        )

        val setPkt = EchonetLiteCodec.buildSetPacket(
            tid = 0x000A,
            deoj = EchonetLiteCodec.DEOJ_AIRCON,
            props = listOf(
                EchonetLiteCodec.EPC_OPERATION_STATUS to byteArrayOf(EchonetLiteCodec.POWER_ON),
                EchonetLiteCodec.EPC_OPERATION_MODE to byteArrayOf(AirconMode.HEAT.code),
                EchonetLiteCodec.EPC_SET_TEMPERATURE to byteArrayOf(22),
            ),
        )
        assertArrayEquals(
            hexToBytes("1081000a05ff010130016103800130b00143b30116"),
            setPkt,
        )
    }

    @Test
    fun `runtime aircon commands enforce pairing, validate params, forward updates, and keep guide under 4096 bytes`() {
        val dir = Files.createTempDirectory("aircon-cmd").toFile()
        val runtime = EchoMuseRuntime
        val gadgetStore = GadgetStateStore(dir)
        val fake = FakeAirconTransport(
            AirconStatus(
                powerOn = false,
                mode = AirconMode.HEAT,
                setTemperature = 21,
                roomTemperature = 19,
                outdoorTemperature = 6,
                fanSpeed = AirconFanSpeed.AUTO,
            ),
        )
        try {
            runtime.attachStoreForTest(gadgetStore, initialState = EchoMuseUiState())
            runtime.setAirconTransportForTest(fake)

            // Unpaired rejection
            assertEquals("unpaired", expectFailure {
                runtime.executeDeviceCommand("aircon.status", JSONObject(), ownerKey = "wrong")
            }.code)
            assertEquals("unpaired", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("power", "on"), ownerKey = "wrong")
            }.code)

            // Pair device
            val pairing = SavedPairing("test", "refresh", "device", "", "", "", "", 0, "none", "gadget-123abc")
            gadgetStore.saveNewPairing(pairing)
            runtime.refreshStateFromDisk()
            val owner = gadgetStore.loadPairing()!!.pairingId

            // Read status
            val statusJson = runtime.executeDeviceCommand("aircon.status", JSONObject(), ownerKey = owner)
            assertEquals("off", statusJson.getString("power"))
            assertEquals("heat", statusJson.getString("mode"))
            assertEquals(21, statusJson.getInt("set_temperature"))
            assertEquals(19, statusJson.getInt("room_temperature"))
            assertEquals(6, statusJson.getInt("outdoor_temperature"))
            assertEquals("auto", statusJson.getString("fan_speed"))

            // Set state
            val updated = runtime.executeDeviceCommand(
                "aircon.set",
                JSONObject()
                    .put("power", "on")
                    .put("mode", "heat")
                    .put("temperature", 23)
                    .put("fan_speed", "low"),
                ownerKey = owner,
            )
            assertEquals(true, fake.lastPower)
            assertEquals(AirconMode.HEAT, fake.lastMode)
            assertEquals(23, fake.lastTemp)
            assertEquals(AirconFanSpeed.LOW, fake.lastFan)
            assertEquals("on", updated.getString("power"))
            assertEquals(23, updated.getInt("set_temperature"))
            assertEquals("low", updated.getString("fan_speed"))

            // Validation failures
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject(), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("power", "maybe"), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("mode", "turbo"), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("temperature", 15), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("temperature", 31), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("aircon.set", JSONObject().put("fan_speed", "silent"), ownerKey = owner)
            }.code)

            // Unavailable error on transport failure
            fake.shouldFail = true
            assertEquals("unavailable", expectFailure {
                runtime.executeDeviceCommand("aircon.status", JSONObject(), ownerKey = owner)
            }.code)

            // device.guide fits within 4096 UTF-8 bytes and documents aircon commands
            val guide = requireNotNull(runtime.buildDeviceDescription("test").guide)
            assertTrue(guide.toByteArray(Charsets.UTF_8).size in 1..4096)
            assertTrue(guide.contains("aircon.status"))
            assertTrue(guide.contains("aircon.set"))
        } finally {
            runtime.setAirconTransportForTest(null)
            runtime.attachStoreForTest(null, initialState = EchoMuseUiState())
            dir.deleteRecursively()
        }
    }
}
