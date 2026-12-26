package com.jd.plugins

import org.junit.Assert.assertEquals
import org.junit.Test

/** replaceWebView 和 backIcon 的地址规则与 iOS、鸿蒙一致。 */
class QXHttpUrlTest {
    @Test
    fun acceptsUrlsProducedByBrowsers() {
        listOf(
            "https://a.com/#/pages/order?id=1",
            "https://a.com/#/p?d={%22a%22:1}",
            "https://a.com/?t=a|b",
            "https://a.com/?p=100%",
            "https://a.com/#/a#b",
            "https://a.com/#/p?n=中文",
            "https://my_host.com:8080/x",
            "HTTP://127.0.0.1:8080/x"
        ).forEach { assertEquals(it, true, validHttpUrl(it)) }
    }

    @Test
    fun rejectsUnsafeOrInvalidUrls() {
        listOf(
            "", "/pages/order", "javascript:alert(1)", "file:///a.html", "https://", "https:///x",
            "https://user:pw@a.com/", "https://a.com:99999/", "https://a.com:x/",
            "https://a.com\\@b.com/", "https://a.com/a b"
        ).forEach { assertEquals(it, false, validHttpUrl(it)) }
    }
}
