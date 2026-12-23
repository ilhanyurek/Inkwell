package com.office.core.ppt

import com.office.core.ole.Cfb
import com.office.core.pptx.Presentation

/** Reads PowerPoint 97-2003 presentations (.ppt) into the same model as newer ones. */
object PptReader {

    class PasswordProtected : IllegalArgumentException("This presentation is password protected")

    private const val STREAM = "PowerPoint Document"

    fun isPpt(bytes: ByteArray): Boolean = Cfb.isCfb(bytes) && runCatching { Cfb.read(bytes).keys.any { it.endsWith(STREAM) } }.getOrDefault(false)

    fun read(bytes: ByteArray): Presentation {
        val streams = Cfb.read(bytes)
        if ("EncryptedSummary" in streams || "EncryptedPackage" in streams) throw PasswordProtected()
        // Files for versions 95 and 97 at once have those of 97 in a folder of their own.
        val folder = streams.keys.filter { it.endsWith(STREAM) }.maxByOrNull { it.length }?.removeSuffix(STREAM) ?: throw IllegalArgumentException("Not a PowerPoint file")
        return PptFile(streams.getValue(folder + STREAM), streams[folder + "Pictures"], streams[folder + "Current User"]).presentation()
    }
}
