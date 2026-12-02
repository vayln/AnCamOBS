package com.ancamobs.app.protocol

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Binary packet writer matching AnCamOBS-plugin's read_frame() protocol:
 *   Bytes 0..7 : uint64_t pts (microseconds, big-endian); -1L (0xFFFFFFFFFFFFFFFF) = codec config
 *   Bytes 8..11: uint32_t payload length (big-endian)
 *   Bytes 12.. : payload bytes
 */
class PacketWriter(private val output: OutputStream) {

    companion object {
        const val NO_PTS: Long = -1L
        private const val HEADER_SIZE = 12
    }

    private val header = ByteArray(HEADER_SIZE)
    private val headerBuf = ByteBuffer.wrap(header)

    @Synchronized
    @Throws(IOException::class)
    fun writePacket(ptsUs: Long, data: ByteArray, offset: Int = 0, length: Int = data.size) {
        if (length <= 0) return
        headerBuf.clear()
        headerBuf.putLong(ptsUs)
        headerBuf.putInt(length)
        output.write(header, 0, HEADER_SIZE)
        output.write(data, offset, length)
        output.flush()
    }

    @Synchronized
    @Throws(IOException::class)
    fun writeConfig(configData: ByteArray, offset: Int = 0, length: Int = configData.size) {
        writePacket(NO_PTS, configData, offset, length)
    }

    @Synchronized
    fun writeStop() {
        try {
            headerBuf.clear()
            headerBuf.putLong(NO_PTS)
            headerBuf.putInt(-1)
            output.write(header, 0, HEADER_SIZE)
            output.flush()
        } catch (_: IOException) {
            // Socket already closed
        }
    }
}
