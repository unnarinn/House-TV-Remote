package app.houseremote.protocol

import java.security.cert.X509Certificate
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle

// Android's KeyEvent.KEYCODE_TV_INPUT_HDMI_1, written out because this module has no Android dependency.
private const val HDMI_1 = 243

/**
 * Where the HDMI inputs of a TV are, by the hardware that its certificate names. Such TVs ignore the keys for them. A
 * wrong address can open something else, so only hardware on which they were tried is here.
 */
private val hdmiAddresses =
    mapOf(
        "G08_4K_GB/G08/Smart TV Pro" to
            (15..18).map {
                "content://android.media.tv/passthrough/com.tcl.tvinput%2F.TvPassThroughService%2FHW$it"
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
