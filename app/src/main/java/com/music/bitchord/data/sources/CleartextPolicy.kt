package com.music.bitchord.data.sources

import android.security.NetworkSecurityPolicy
import com.music.bitchord.subsonic.SubsonicConfig
import com.music.bitchord.data.sources.module.ModuleSandboxPolicy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Whether BitChord may send plain HTTP to [url].
 *
 * The manifest allows cleartext so the user's own Subsonic server can be
 * reached over LAN HTTP; this policy narrows it to exactly the configured
 * server origin (scheme, host and port). Every other cleartext URL is refused.
 */
internal fun cleartextPermitted(url: String): Boolean {
    val host = url.trim().toHttpUrlOrNull()?.host ?: return false
    val platform = runCatching { NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host) }
        .getOrDefault(false)
    if (!platform) return false
    return SubsonicConfig.cleartextAllowed(url)
}

/**
 * This phone, an address on the local network, or a `.local` (mDNS) name such
 * as `nas.local`, which only ever resolves on the local network. Never a
 * public host, and never link-local.
 */
internal fun isLocalNetworkHost(host: String): Boolean {
    val h = host.lowercase().trimEnd('.')
    if (h.endsWith(".local") && ModuleSandboxPolicy.ipLiteral(h) == null) return true
    return ModuleSandboxPolicy.isLocalOrPrivateHost(h) && !ModuleSandboxPolicy.isLinkLocal(h)
}
