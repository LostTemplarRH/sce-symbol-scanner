package dev.losttemplar.symboldb

private val KnownLibraries = mutableSetOf(
    "libcdvd",
    "libdma",
    "libgraph",
    "libipu",
    "libkernl",
    "libmc",
    "libpad",
    "libpad2",
    "libpkt",
    "libsdr",
    "libmrpc",
    "libdbc",
    "libtimer",
    "libvu0",
    "libgp",
    "libscf",
    "libmpeg",
    "libmtap",
    "libmsin",
    "libmc2",
    "libpc",
    "spu2mem",
    "librspu2",
    "libhttp",
    "libhttps",
    "libnet",
    "netcnfif",
    "eenetctl",
    "ent_smap",
    "ent_ppp",
    "ent_eth",
    "ntguicnf",
    "bnnetcnf",
    "netifmc2",
    "base64",
    "libccc",
    "libpfont",
    "liberx",
    "libsk",
    "libhig",
    "libhip",
    "libusbkb",
    "libeyety",
    "libsein",
    "libinsck",
    "libvib",
    "libnetif",
    "libeenet",
    "libatok",
    "usbpspcm",
    "netglue",
    "libcheck",
    "liblout",
    "libmcx",
    "libqp",
    "libexcep"
)

private fun find(data: ByteArray, offset: Int): Int {
    for (i in offset..<(data.count() - 16)) {
        if (data[i].toInt().toChar() == 'P') {
            if (data[i + 1].toInt().toChar() == 's' && data[i + 2].toInt().toChar() == 'I' && data[i + 3].toInt()
                    .toChar() == 'I'
            ) {
                return i
            }
        }
    }
    return -1
}

class Version(val major: UInt, val minor: UInt, val patch: UInt, val extra: UInt?) {
    companion object {
        fun fromString(string: String): Version? {
            try {
                val parts = string.replace('-', '.').split('.').map { it.toUInt() }
                if (parts.count() < 2 || parts.count() > 4) return null
                if (parts.count() == 3) {
                    return Version(parts[0], parts[1], parts[2], null)
                } else {
                    return Version(parts[0], parts[1], parts[2], parts[3])
                }
            } catch (e: NumberFormatException) {
                return null
            }
        }
    }

    fun matchesUpToMinor(other: Version): Boolean = (major == other.major && minor == other.minor)

    override fun toString(): String {
        return if (extra == null) "%d.%d.%d".format(
            major.toLong(),
            minor.toLong(),
            patch.toLong()
        ) else if (extra < 10u) "%d.%d.%d.%d".format(
            major.toLong(),
            minor.toLong(),
            patch.toLong(),
            extra.toLong()
        ) else "%d.%d.%d-%d".format(
            major.toLong(),
            minor.toLong(),
            patch.toLong(),
            extra.toLong()
        )
    }
}

class LibraryVersionScanner {
    fun scan(data: ByteArray): Map<String, Version> {
        val versions = mutableMapOf<String, Version>()
        var i = find(data, 0)
        while (i != -1) {
            val name = String(data, i + 4, 8, Charsets.US_ASCII).trimEnd()
            if (name in KnownLibraries) {
                val versionRaw = data.copyOfRange(i + 12, i + 16)
                val major = versionRaw[0].toUInt() - 0x30u
                val minor = versionRaw[1].toUInt() - 0x30u
                var patch: UInt = 0u
                var extra: UInt? = null
                if (versionRaw[2] != 0.toByte()) {
                    patch = versionRaw[2].toUInt() - 0x30u
                }
                if (versionRaw[3] != 0.toByte()) {
                    val value = versionRaw[3].toUInt()
                    if (value in 0x30u..<0x39u) {
                        if (value != 0x30u) extra = value - 0x30u
                    } else {
                        extra = value
                    }
                }
                versions[name] = Version(major, minor, patch, extra)
            }
            i = find(data, i + 16)
        }
        return versions
    }
}