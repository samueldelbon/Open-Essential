package com.craft.capturespace.data

import org.json.JSONObject
import java.util.Locale

/**
 * Facts about a capture found by code, not by the model, stored as JSON in the card's `meta` column:
 * a document's file type, name, title and page count, or a shared link's public preview.
 */
object Meta {
    /** [cover]: a picture of the file's first page (PDF) or the thumbnail saved inside it (Office), on this phone. */
    data class Doc(val name: String?, val kind: String, val label: String, val pages: Int?, val unit: String, val title: String?, val cover: String? = null)

    /**
     * A shared link. [state]: "new" (not fetched), "asked" (waiting for the person's choice),
     * "skipped" (they chose Not now / previews off), "ok", or a failure: "login", "offline",
     * "timeout", "blocked", "notfound", "error". [message] is the reason shown for a failure.
     */
    data class Link(
        val url: String,
        val state: String = "new",
        val finalUrl: String? = null,
        val site: String? = null,
        val title: String? = null,
        val description: String? = null,
        val author: String? = null,
        val kind: String? = null,
        val image: String? = null,
        val message: String? = null,
        val fetchedAt: Long = 0,
    ) {
        val ok get() = state == "ok"
        val failed get() = state in setOf("login", "offline", "timeout", "blocked", "notfound", "error")
        val host: String
            get() = runCatching { java.net.URI(fixDomainSpaces(finalUrl ?: url)).host?.removePrefix("www.") }
                .getOrNull() ?: fixDomainSpaces(url)
    }

    /** "1 page", "12 pages", "1 slide"... */
    fun count(n: Int, unit: String): String = "$n " + if (n == 1) unit.removeSuffix("s") else unit

    fun doc(json: String?): Doc? = parse(json)?.optJSONObject("doc")?.let { o ->
        Doc(o.str("name"), o.optString("kind"), o.optString("label"), o.optInt("pages").takeIf { it > 0 }, o.optString("unit", "pages"), o.str("title"), o.str("cover"))
    }

    fun link(json: String?): Link? = parse(json)?.optJSONObject("link")?.let { o ->
        Link(o.optString("url"), o.optString("state", "new"), o.str("final_url"), o.str("site"), o.str("title"), o.str("description"),
            o.str("author"), o.str("kind"), o.str("image"), o.str("message"), o.optLong("fetched_at"))
    }

    fun of(doc: Doc): String = JSONObject().put("doc", JSONObject().apply {
        doc.name?.let { put("name", it) }; put("kind", doc.kind); put("label", doc.label)
        doc.pages?.let { put("pages", it) }; put("unit", doc.unit); doc.title?.let { put("title", it) }; doc.cover?.let { put("cover", it) }
    }).toString()

    fun of(l: Link): String = JSONObject().put("link", JSONObject().apply {
        put("url", l.url); put("state", l.state)
        l.finalUrl?.let { put("final_url", it) }; l.site?.let { put("site", it) }; l.title?.let { put("title", it) }
        l.description?.let { put("description", it) }; l.author?.let { put("author", it) }; l.kind?.let { put("kind", it) }
        l.image?.let { put("image", it) }; l.message?.let { put("message", it) }; if (l.fetchedAt > 0) put("fetched_at", l.fetchedAt)
    }).toString()

    private fun parse(json: String?): JSONObject? = if (json.isNullOrBlank()) null else try { JSONObject(json) } catch (_: Exception) { null }
    private fun JSONObject.str(k: String): String? = optString(k).trim().takeIf { has(k) && it.isNotEmpty() }

    private val commonTlds = setOf(
        "com", "org", "net", "io", "es", "gov", "edu", "co", "app", "dev", "ai", "me", "info",
        "biz", "tv", "uk", "de", "fr", "mx", "ar", "cl", "pe", "us", "ca", "it", "nl", "ru",
        "jp", "cn", "br", "eu", "online", "site", "xyz", "gg", "ly", "be", "to", "in", "gl",
        "so", "fm", "sh", "tech", "store", "blog",
    )
    private val domainWithSpacesRx = Regex(
        """(?i)(?<![a-z0-9@])((?:https?://)?(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\s*\.\s*)+[a-z]{2,})(?![a-z0-9-])"""
    )
    private val linkLabels = setOf("link", "enlace", "url", "website", "sitio", "web", "página", "pagina", "site")

    /**
     * Joins a domain split by spaces ("github. com", "github .com") without touching ordinary
     * sentences: only domains with a scheme, "www.", or a well-known ending are fixed.
     */
    fun fixDomainSpaces(text: String): String {
        if (!text.contains('.') || !Regex("""\s*\.\s*""").containsMatchIn(text)) return text
        return domainWithSpacesRx.replace(text) { m ->
            val raw = m.value
            val joined = raw.replace(Regex("""\s*\.\s*"""), ".")
            val hasScheme = joined.startsWith("http://", true) || joined.startsWith("https://", true)
            val tld = joined.substringAfterLast('.').lowercase(Locale.ROOT)
            if (hasScheme || joined.lowercase(Locale.ROOT).startsWith("www.") || tld in commonTlds) joined else raw
        }
    }

    /** The web address a detail row points to, if it is a link row or holds a full URL. */
    fun urlOf(label: String, value: String): String? {
        val v = fixDomainSpaces(value.trim())
        if (v.startsWith("http://", true) || v.startsWith("https://", true)) return v
        val l = label.trim().lowercase(Locale.ROOT)
        if (l in linkLabels && Regex("""^[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*)?$""", RegexOption.IGNORE_CASE).matches(v)) {
            return "https://$v"
        }
        return null
    }

    /** Comparable form of a URL: no scheme, no "www.", no trailing slash. */
    fun canonicalUrl(url: String): String =
        url.trim().lowercase(Locale.ROOT)
            .replace(Regex("^https?://"), "")
            .removePrefix("www.")
            .trimEnd('/')

    /**
     * One detail row per destination: drops repeats such as "Link: github.com" together with
     * "Enlace: https://github.com/…", preferring the more specific address when both exist.
     */
    fun dedupeDetails(items: List<Detail>): List<Detail> {
        val out = ArrayList<Detail>()
        for (d in items) {
            val fixed = d.copy(value = fixDomainSpaces(d.value))
            val url = urlOf(fixed.label, fixed.value)
            if (url == null) { out += fixed; continue }
            val canon = canonicalUrl(url)
            val host = canon.substringBefore('/')
            val hasPath = canon.contains('/')
            var handled = false
            for (i in out.indices) {
                val existingUrl = urlOf(out[i].label, out[i].value) ?: continue
                val existingCanon = canonicalUrl(existingUrl)
                val existingHost = existingCanon.substringBefore('/')
                val existingHasPath = existingCanon.contains('/')
                if (canon == existingCanon) { handled = true; break }
                if (existingHost == host && (!hasPath || !existingHasPath)) {
                    if (hasPath && !existingHasPath) out[i] = out[i].copy(value = fixed.value)
                    handled = true; break
                }
            }
            if (!handled) out += fixed
        }
        return out
    }
}
