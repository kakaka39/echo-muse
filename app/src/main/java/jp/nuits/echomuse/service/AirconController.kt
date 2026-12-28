package jp.nuits.echomuse.service

import android.content.Context
import android.net.wifi.WifiManager
import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger

enum class AirconMode(val wireName: String, val code: Byte) {
    AUTO("auto", 0x41.toByte()),
    COOL("cool", 0x42.toByte()),
    HEAT("heat", 0x43.toByte()),
    DRY("dry", 0x44.toByte()),
    FAN("fan", 0x45.toByte());

    companion object {
        fun fromWire(raw: String?): AirconMode? =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }

        fun fromCode(code: Byte): AirconMode? =
            entries.firstOrNull { it.code == code }
    }
}

enum class AirconFanSpeed(val wireName: String, val code: Byte) {
    AUTO("auto", 0x41.toByte()),
    LOW("low", 0x32.toByte()),
    MEDIUM("medium", 0x34.toByte()),
    HIGH("high", 0x37.toByte());

    fun next(): AirconFanSpeed = when (this) {
        AUTO -> LOW
        LOW -> MEDIUM
        MEDIUM -> HIGH
        HIGH -> AUTO
    }

    companion object {
        fun fromWire(raw: String?): AirconFanSpeed? =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }

        fun fromCode(code: Byte): AirconFanSpeed? = when (code.toInt() and 0xFF) {
            0x41 -> AUTO
            in 0x31..0x33 -> LOW
            in 0x34..0x35 -> MEDIUM
            in 0x36..0x38 -> HIGH
            else -> null
        }
    }
}

data class AirconStatus(
    val powerOn: Boolean,
    val mode: AirconMode?,
    val setTemperature: Int?,
    val roomTemperature: Int?,
    val outdoorTemperature: Int?,
    val fanSpeed: AirconFanSpeed?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("power", if (powerOn) "on" else "off")
        .put("mode", mode?.wireName ?: JSONObject.NULL)
        .put("set_temperature", setTemperature ?: JSONObject.NULL)
        .put("room_temperature", roomTemperature ?: JSONObject.NULL)
        .put("outdoor_temperature", outdoorTemperature ?: JSONObject.NULL)
        .put("fan_speed", fanSpeed?.wireName ?: JSONObject.NULL)
}

data class EchonetResponse(
    val tid: Int,
    val seoj: Int,
    val deoj: Int,
    val esv: Int,
    val properties: Map<Int, ByteArray>,
)

object EchonetLiteCodec {
    const val EHD_ECHONET_LITE = 0x1081
    const val SEOJ_CONTROLLER = 0x05FF01
    const val DEOJ_NODE_PROFILE = 0x0EF001
    const val DEOJ_AIRCON = 0x013001
    const val ESV_SETC = 0x61
    const val ESV_GET = 0x62
    const val ESV_SET_RES = 0x71
    const val ESV_GET_RES = 0x72
    const val ESV_SET_SNA = 0x51

    const val EPC_OPERATION_STATUS = 0x80
    const val EPC_FAN_SPEED = 0xA0
    const val EPC_OPERATION_MODE = 0xB0
    const val EPC_SET_TEMPERATURE = 0xB3
    const val EPC_ROOM_TEMPERATURE = 0xBB
    const val EPC_OUTDOOR_TEMPERATURE = 0xBE
    const val EPC_SELF_NODE_INSTANCE_LIST_S = 0xD6

    const val POWER_ON: Byte = 0x30
    const val POWER_OFF: Byte = 0x31

    const val MIN_TEMPERATURE = 16
    const val MAX_TEMPERATURE = 30

    val STATUS_EPCS = listOf(
        EPC_OPERATION_STATUS,
        EPC_OPERATION_MODE,
        EPC_SET_TEMPERATURE,
        EPC_ROOM_TEMPERATURE,
        EPC_OUTDOOR_TEMPERATURE,
        EPC_FAN_SPEED,
    )

    fun buildGetPacket(tid: Int, deoj: Int, epcs: List<Int>): ByteArray {
        val out = ByteArray(12 + epcs.size * 2)
        writeHeader(out, tid, SEOJ_CONTROLLER, deoj, ESV_GET, epcs.size)
        var i = 12
        for (epc in epcs) {
            out[i++] = (epc and 0xFF).toByte()
            out[i++] = 0
        }
        return out
    }

    fun buildSetPacket(tid: Int, deoj: Int, props: List<Pair<Int, ByteArray>>): ByteArray {
        val payloadSize = props.sumOf { 2 + it.second.size }
        val out = ByteArray(12 + payloadSize)
        writeHeader(out, tid, SEOJ_CONTROLLER, deoj, ESV_SETC, props.size)
        var i = 12
        for ((epc, edt) in props) {
            out[i++] = (epc and 0xFF).toByte()
            out[i++] = (edt.size and 0xFF).toByte()
            edt.copyInto(out, destinationOffset = i)
            i += edt.size
        }
        return out
    }

    private fun writeHeader(out: ByteArray, tid: Int, seoj: Int, deoj: Int, esv: Int, opc: Int) {
        out[0] = ((EHD_ECHONET_LITE shr 8) and 0xFF).toByte()
        out[1] = (EHD_ECHONET_LITE and 0xFF).toByte()
        out[2] = ((tid shr 8) and 0xFF).toByte()
        out[3] = (tid and 0xFF).toByte()
        out[4] = ((seoj shr 16) and 0xFF).toByte()
        out[5] = ((seoj shr 8) and 0xFF).toByte()
        out[6] = (seoj and 0xFF).toByte()
        out[7] = ((deoj shr 16) and 0xFF).toByte()
        out[8] = ((deoj shr 8) and 0xFF).toByte()
        out[9] = (deoj and 0xFF).toByte()
        out[10] = (esv and 0xFF).toByte()
        out[11] = (opc and 0xFF).toByte()
    }

    fun parseResponse(data: ByteArray, length: Int = data.size): EchonetResponse? {
        if (length < 12 || length > data.size) return null
        val ehd = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        if (ehd != EHD_ECHONET_LITE) return null
        val tid = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        val seoj = ((data[4].toInt() and 0xFF) shl 16) or
            ((data[5].toInt() and 0xFF) shl 8) or
            (data[6].toInt() and 0xFF)
        val deoj = ((data[7].toInt() and 0xFF) shl 16) or
            ((data[8].toInt() and 0xFF) shl 8) or
            (data[9].toInt() and 0xFF)
        val esv = data[10].toInt() and 0xFF
        val opc = data[11].toInt() and 0xFF
        val props = LinkedHashMap<Int, ByteArray>(opc)
        var idx = 12
        repeat(opc) {
            if (idx + 2 > length) return null
            val epc = data[idx].toInt() and 0xFF
            val pdc = data[idx + 1].toInt() and 0xFF
            idx += 2
            if (idx + pdc > length) return null
            props[epc] = data.copyOfRange(idx, idx + pdc)
            idx += pdc
        }
        return EchonetResponse(tid = tid, seoj = seoj, deoj = deoj, esv = esv, properties = props)
    }

    fun parseNodeHasAircon(resp: EchonetResponse): Boolean {
        val edt = resp.properties[EPC_SELF_NODE_INSTANCE_LIST_S] ?: return false
        if (edt.isEmpty()) return false
        val count = edt[0].toInt() and 0xFF
        if (edt.size < 1 + count * 3) return false
        for (i in 0 until count) {
            val base = 1 + i * 3
            val eoj = ((edt[base].toInt() and 0xFF) shl 16) or
                ((edt[base + 1].toInt() and 0xFF) shl 8) or
                (edt[base + 2].toInt() and 0xFF)
            if (eoj == DEOJ_AIRCON) return true
        }
        return false
    }

    fun parseAirconStatus(resp: EchonetResponse): AirconStatus? {
        if (resp.seoj != DEOJ_AIRCON) return null
        val powerByte = resp.properties[EPC_OPERATION_STATUS]?.firstOrNull() ?: return null
        val powerOn = when (powerByte) {
            POWER_ON -> true
            POWER_OFF -> false
            else -> return null
        }
        val mode = resp.properties[EPC_OPERATION_MODE]?.firstOrNull()?.let { AirconMode.fromCode(it) }
        val setTempRaw = resp.properties[EPC_SET_TEMPERATURE]?.firstOrNull()?.toInt()?.and(0xFF)
        val setTemperature = setTempRaw?.takeIf { it in 0..50 && it != 0xFD }
        val roomTemperature = resp.properties[EPC_ROOM_TEMPERATURE]?.firstOrNull()?.let(::decodeSignedTemp)
        val outdoorTemperature = resp.properties[EPC_OUTDOOR_TEMPERATURE]?.firstOrNull()?.let(::decodeSignedTemp)
        val fanSpeed = resp.properties[EPC_FAN_SPEED]?.firstOrNull()?.let { AirconFanSpeed.fromCode(it) }
        return AirconStatus(
            powerOn = powerOn,
            mode = mode,
            setTemperature = setTemperature,
            roomTemperature = roomTemperature,
            outdoorTemperature = outdoorTemperature,
            fanSpeed = fanSpeed,
        )
    }

    private fun decodeSignedTemp(raw: Byte): Int? {
        val unsigned = raw.toInt() and 0xFF
        if (unsigned == 0x7E || unsigned == 0x7F || unsigned == 0x80) return null
        return raw.toInt()
    }
}

class AirconStore(private val file: File) {
    fun loadIp(): String? {
        if (!file.exists()) return null
        return try {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            obj.optString("ip", "").trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun saveIp(ip: String) {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return
        val parent = file.parentFile ?: throw IOException("Missing parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create settings directory")
        }
        val payload = JSONObject().put("ip", trimmed).toString().encodeToByteArray()
        val temp = File.createTempFile("aircon-", ".tmp", parent)
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            try {
                temp.delete()
            } catch (_: Exception) {
            }
            if (e is IOException) throw e
            throw IOException("Failed to save aircon cache", e)
        }
    }
}

interface AirconTransport {
    fun fetchStatus(): AirconStatus
    fun setState(
        power: Boolean? = null,
        mode: AirconMode? = null,
        temperature: Int? = null,
        fanSpeed: AirconFanSpeed? = null,
    ): AirconStatus
}

class EchonetAirconClient(
    private val context: Context,
    private val store: AirconStore,
) : AirconTransport {
    private val lock = Any()
    private val tidCounter = AtomicInteger(1)

    private fun nextTid(): Int = tidCounter.getAndIncrement() and 0xFFFF

    private fun openBoundSocket(): DatagramSocket = DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(ECHONET_PORT))
    }

    override fun fetchStatus(): AirconStatus = synchronized(lock) {
        val cachedIp = store.loadIp()
        if (cachedIp != null) {
            val status = runCatching { fetchStatusUnicast(cachedIp) }.getOrNull()
            if (status != null) return status
        }
        return discoverAndFetch()
    }

    override fun setState(
        power: Boolean?,
        mode: AirconMode?,
        temperature: Int?,
        fanSpeed: AirconFanSpeed?,
    ): AirconStatus = synchronized(lock) {
        val props = buildList {
            if (power != null) {
                add(
                    EchonetLiteCodec.EPC_OPERATION_STATUS to byteArrayOf(
                        if (power) EchonetLiteCodec.POWER_ON else EchonetLiteCodec.POWER_OFF,
                    ),
                )
            }
            if (mode != null) {
                add(EchonetLiteCodec.EPC_OPERATION_MODE to byteArrayOf(mode.code))
            }
            if (temperature != null) {
                add(
                    EchonetLiteCodec.EPC_SET_TEMPERATURE to byteArrayOf(
                        temperature.coerceIn(
                            EchonetLiteCodec.MIN_TEMPERATURE,
                            EchonetLiteCodec.MAX_TEMPERATURE,
                        ).toByte(),
                    ),
                )
            }
            if (fanSpeed != null) {
                add(EchonetLiteCodec.EPC_FAN_SPEED to byteArrayOf(fanSpeed.code))
            }
        }
        if (props.isEmpty()) {
            return fetchStatus()
        }

        val initialIp = store.loadIp() ?: discoverIp()
            ?: throw IOException("Air conditioner not found on local network")

        val sentOk = sendSetUnicast(initialIp, props)
        if (!sentOk) {
            val rediscoveredIp = discoverIp()
                ?: throw IOException("Air conditioner did not respond")
            if (!sendSetUnicast(rediscoveredIp, props)) {
                throw IOException("Failed to apply air conditioner command")
            }
            return fetchStatusUnicast(rediscoveredIp)
                ?: throw IOException("Failed to read updated air conditioner status")
        }

        return fetchStatusUnicast(initialIp) ?: discoverAndFetch()
    }

    private fun discoverAndFetch(): AirconStatus {
        val (foundIp, directStatus) = discoverWithStatus()
        if (directStatus != null) {
            return directStatus
        }
        if (foundIp != null) {
            return fetchStatusUnicast(foundIp)
                ?: throw IOException("Air conditioner found but status request timed out")
        }
        throw IOException("Air conditioner not found on local network")
    }

    private fun discoverIp(): String? = discoverWithStatus().first

    private fun discoverWithStatus(): Pair<String?, AirconStatus?> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifi?.createMulticastLock("echomuse_echonet")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
        var socket: DatagramSocket? = null
        try {
            socket = openBoundSocket()
            val mcast = InetAddress.getByName(MULTICAST_ADDR)
            val tidNode = nextTid()
            val tidAc = nextTid()
            val nodePkt = EchonetLiteCodec.buildGetPacket(
                tid = tidNode,
                deoj = EchonetLiteCodec.DEOJ_NODE_PROFILE,
                epcs = listOf(EchonetLiteCodec.EPC_SELF_NODE_INSTANCE_LIST_S),
            )
            val acPkt = EchonetLiteCodec.buildGetPacket(
                tid = tidAc,
                deoj = EchonetLiteCodec.DEOJ_AIRCON,
                epcs = EchonetLiteCodec.STATUS_EPCS,
            )
            socket.send(DatagramPacket(nodePkt, nodePkt.size, mcast, ECHONET_PORT))
            socket.send(DatagramPacket(acPkt, acPkt.size, mcast, ECHONET_PORT))

            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + DISCOVER_TIMEOUT_MS
            var foundIp: String? = null
            var foundStatus: AirconStatus? = null
            while (true) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 0) break
                socket.soTimeout = remaining.coerceAtMost(500)
                val recv = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(recv)
                } catch (_: SocketTimeoutException) {
                    if (foundStatus != null) break
                    continue
                }
                val ip = recv.address?.hostAddress ?: continue
                val resp = EchonetLiteCodec.parseResponse(recv.data, recv.length) ?: continue
                if (resp.esv != EchonetLiteCodec.ESV_GET_RES) continue
                if (resp.tid == tidAc && resp.seoj == EchonetLiteCodec.DEOJ_AIRCON) {
                    val status = EchonetLiteCodec.parseAirconStatus(resp)
                    if (status != null) {
                        foundIp = ip
                        foundStatus = status
                        runCatching { store.saveIp(ip) }
                        break
                    }
                } else if (resp.tid == tidNode && resp.seoj == EchonetLiteCodec.DEOJ_NODE_PROFILE) {
                    if (EchonetLiteCodec.parseNodeHasAircon(resp)) {
                        foundIp = ip
                        runCatching { store.saveIp(ip) }
                    }
                }
            }
            return foundIp to foundStatus
        } finally {
            socket?.close()
            if (multicastLock?.isHeld == true) {
                runCatching { multicastLock.release() }
            }
        }
    }

    private fun fetchStatusUnicast(ip: String): AirconStatus? {
        var socket: DatagramSocket? = null
        return try {
            socket = openBoundSocket()
            val target = InetAddress.getByName(ip)
            val tid = nextTid()
            val pkt = EchonetLiteCodec.buildGetPacket(
                tid = tid,
                deoj = EchonetLiteCodec.DEOJ_AIRCON,
                epcs = EchonetLiteCodec.STATUS_EPCS,
            )
            socket.send(DatagramPacket(pkt, pkt.size, target, ECHONET_PORT))

            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + UNICAST_TIMEOUT_MS
            while (true) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 0) return null
                socket.soTimeout = remaining
                val recv = DatagramPacket(buf, buf.size)
                socket.receive(recv)
                if (recv.address?.hostAddress != ip) continue
                val resp = EchonetLiteCodec.parseResponse(recv.data, recv.length) ?: continue
                if (resp.tid != tid || resp.seoj != EchonetLiteCodec.DEOJ_AIRCON) continue
                if (resp.esv != EchonetLiteCodec.ESV_GET_RES) continue
                return EchonetLiteCodec.parseAirconStatus(resp)
            }
            null
        } catch (_: SocketTimeoutException) {
            null
        } finally {
            socket?.close()
        }
    }

    private fun sendSetUnicast(ip: String, props: List<Pair<Int, ByteArray>>): Boolean {
        var socket: DatagramSocket? = null
        return try {
            socket = openBoundSocket()
            val target = InetAddress.getByName(ip)
            val tid = nextTid()
            val pkt = EchonetLiteCodec.buildSetPacket(
                tid = tid,
                deoj = EchonetLiteCodec.DEOJ_AIRCON,
                props = props,
            )
            socket.send(DatagramPacket(pkt, pkt.size, target, ECHONET_PORT))

            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + UNICAST_TIMEOUT_MS
            while (true) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 0) return false
                socket.soTimeout = remaining
                val recv = DatagramPacket(buf, buf.size)
                socket.receive(recv)
                if (recv.address?.hostAddress != ip) continue
                val resp = EchonetLiteCodec.parseResponse(recv.data, recv.length) ?: continue
                if (resp.tid != tid || resp.seoj != EchonetLiteCodec.DEOJ_AIRCON) continue
                if (resp.esv == EchonetLiteCodec.ESV_SET_RES) return true
                if (resp.esv == EchonetLiteCodec.ESV_SET_SNA) return false
            }
            false
        } catch (_: SocketTimeoutException) {
            false
        } finally {
            socket?.close()
        }
    }

    companion object {
        const val MULTICAST_ADDR = "224.0.23.0"
        const val ECHONET_PORT = 3610
        private const val DISCOVER_TIMEOUT_MS = 2_500L
        private const val UNICAST_TIMEOUT_MS = 1_500L
    }
}

class AirconCommandHandler(private val transport: AirconTransport) {
    fun status(): JSONObject = try {
        transport.fetchStatus().toJson()
    } catch (e: CommandFailure) {
        throw e
    } catch (_: Exception) {
        throw CommandFailure("unavailable", "Air conditioner did not respond.")
    }

    fun set(params: JSONObject): JSONObject {
        val hasPower = params.has("power")
        val hasMode = params.has("mode")
        val hasTemp = params.has("temperature")
        val hasFan = params.has("fan_speed")
        if (!hasPower && !hasMode && !hasTemp && !hasFan) {
            throw CommandFailure("invalid_params", "At least one setting must be provided")
        }

        val parsedPower = if (hasPower) {
            val raw = params.opt("power")
            if (raw !is String) {
                throw CommandFailure("invalid_params", "power must be on or off")
            }
            when (raw.trim().lowercase()) {
                "on" -> true
                "off" -> false
                else -> throw CommandFailure("invalid_params", "power must be on or off")
            }
        } else null

        val parsedMode = if (hasMode) {
            val raw = params.opt("mode")
            if (raw !is String) {
                throw CommandFailure("invalid_params", "mode must be auto, cool, heat, dry, or fan")
            }
            AirconMode.fromWire(raw)
                ?: throw CommandFailure("invalid_params", "mode must be auto, cool, heat, dry, or fan")
        } else null

        val parsedTemp = if (hasTemp) {
            parseStrictInt(params.opt("temperature"))
                ?.takeIf { it in EchonetLiteCodec.MIN_TEMPERATURE..EchonetLiteCodec.MAX_TEMPERATURE }
                ?: throw CommandFailure(
                    "invalid_params",
                    "temperature must be an integer from ${EchonetLiteCodec.MIN_TEMPERATURE} to ${EchonetLiteCodec.MAX_TEMPERATURE}",
                )
        } else null

        val parsedFan = if (hasFan) {
            val raw = params.opt("fan_speed")
            if (raw !is String) {
                throw CommandFailure("invalid_params", "fan_speed must be auto, low, medium, or high")
            }
            AirconFanSpeed.fromWire(raw)
                ?: throw CommandFailure("invalid_params", "fan_speed must be auto, low, medium, or high")
        } else null

        return try {
            transport.setState(
                power = parsedPower,
                mode = parsedMode,
                temperature = parsedTemp,
                fanSpeed = parsedFan,
            ).toJson()
        } catch (e: CommandFailure) {
            throw e
        } catch (_: Exception) {
            throw CommandFailure("unavailable", "Air conditioner did not respond.")
        }
    }
}
