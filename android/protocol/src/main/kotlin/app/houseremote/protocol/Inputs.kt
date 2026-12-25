package app.houseremote.protocol

import java.security.cert.X509Certificate
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle

private const val HDMI_1 = 243

/**
 * Where the HDMI inputs of a TV are, by the hardware that its certificate names. Such TVs ignore the keys for them. The
 * addresses differ even between TVs that call themselves the same, and a wrong one can open something else, so only a
 * TV on which they were tried is here.
 */
private val hdmiAddresses =
    mapOf(
        "G08_4K_GB/G08/Smart TV Pro" to
            listOf(1413744128, 1413744384, 1413744640, 1413745664).map {
                "content://android.media.tv/passthrough/" +
                    "com.tcl.tvinput%2F.passthroughinput.TvPassThroughService%2FHW$it"
            },
    )

/** Key codes and the links that do on this TV what those keys should. */
internal fun X509Certificate.inputLinks(): Map<Int, String> =
    hdmiAddresses[hardware()].orEmpty().withIndex().associate { (i, address) -> HDMI_1 + i to address }

/** Such as "darcy/darcy/SHIELD Android TV". Null on a TV with older software, which writes it elsewhere. */
private fun X509Certificate.hardware() =
    X500Name.getInstance(subjectX500Principal.encoded)
        .getRDNs(BCStyle.DN_QUALIFIER)
        .firstOrNull()
        ?.first
        ?.value
        ?.toString()
