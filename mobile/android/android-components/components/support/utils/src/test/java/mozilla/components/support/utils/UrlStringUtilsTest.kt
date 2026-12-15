/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.support.utils

import android.annotation.SuppressLint
import android.text.SpannableString
import android.text.Spanned
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.regex.Pattern
import mozilla.components.support.ktx.util.UrlStringUtils
import mozilla.components.support.ktx.util.UrlStringUtils.isSearchTerm
import mozilla.components.support.ktx.util.UrlStringUtils.isURLLike
import mozilla.components.support.ktx.util.UrlStringUtils.toLosslessDisplayUrl
import mozilla.components.support.ktx.util.UrlStringUtils.toLosslessEditableUrl
import mozilla.components.support.ktx.util.UrlStringUtils.toNormalizedURL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UrlStringUtilsTest {

    private val hasKnownSuffix = { host: String ->
        host.substringAfterLast('.') in setOf("com", "org", "net", "de", "uk", "md", "py", "bar", "рф", "io", "ck")
    }

    @Before
    fun configurePatternFlags() {
        UrlStringUtils.flags = Pattern.UNICODE_CHARACTER_CLASS
    }

    @Test
    fun toNormalizedURL() {
        val expectedUrl = "http://mozilla.org"
        assertEquals(expectedUrl, toNormalizedURL("http://mozilla.org"))
        assertEquals(expectedUrl, toNormalizedURL("  http://mozilla.org  "))
        assertEquals(expectedUrl, toNormalizedURL("mozilla.org"))
        assertEquals(expectedUrl, toNormalizedURL("HTTP://mozilla.org"))
        assertEquals("file:///mnt/sdcard/", toNormalizedURL("file:///mnt/sdcard/"))
        assertEquals("http://mozilla.org", toNormalizedURL(" http://mozilla.org"))
        assertEquals("http://localhost", toNormalizedURL("localhost"))

        assertEquals(
            "https://www.mozilla.org/en-US/internet-health/",
            toNormalizedURL("https://www.mozilla.org/en-US/internet-health/"),
        )
    }

    @Test
    fun `toNormalizedURL encodes only the spaces after the authority of HTTP and HTTPS URLs`() {
        assertEquals("http://example.com/a%20b?q=c%20d#e%20f", toNormalizedURL("example.com/a b?q=c d#e f"))
        assertEquals("https://example.com/a%20b%2520", toNormalizedURL("https://example.com/a b%2520"))
        assertEquals("http://some words", toNormalizedURL("some words"))
        assertEquals("custom:a b", toNormalizedURL("custom:a b"))
    }

    @Test
    fun isUrlLike() {
        assertFalse(isURLLike("inurl:mozilla.org advanced search"))
        assertFalse(isURLLike("sf: help"))
        assertFalse(isURLLike("mozilla./~"))
        assertFalse(isURLLike("cnn.com politics"))

        assertTrue(isURLLike("about:config"))
        assertTrue(isURLLike("about:config:8000"))
        assertTrue(isURLLike("file:///home/user/myfile.html"))
        assertTrue(isURLLike("file://////////////home//user/myfile.html"))
        assertTrue(isURLLike("file://C:\\Users\\user\\myfile.html"))
        assertTrue(isURLLike("http://192.168.255.255"))
        assertTrue(isURLLike("link.unknown"))
        // A host that ends in a number must be a valid IPv4 address, as in the URL standard
        // (EndsInANumber in netwerk/base/IPv4Parser.cpp).
        assertTrue(isURLLike("3.14.2019"))
        assertFalse(isURLLike("3-four.14.2019"))
        assertFalse(isURLLike("3-3.3"))
        assertTrue(isURLLike(" cnn.com "))
        assertTrue(isURLLike(" cnn.com"))
        assertTrue(isURLLike("cnn.com "))
        assertTrue(isURLLike("mozilla.com/~userdir"))
        assertTrue(isURLLike("my-domain.com"))
        assertTrue(isURLLike("http://faß.de//"))
        assertTrue(isURLLike("cnn.cơḿ"))
        assertTrue(isURLLike("cnn.çơḿ"))

        // Examples from the code comments:
        assertTrue(isURLLike("c-c.com"))
        assertTrue(isURLLike("c-c-c-c.c-c-c"))
        assertTrue(isURLLike("c-http://c.com"))
        assertTrue(isURLLike("about-mozilla:mozilla"))
        assertTrue(isURLLike("c-http.d-x"))
        assertTrue(isURLLike("www.c.-"))
        assertTrue(isURLLike("www.c-c.-"))

        assertFalse(isURLLike(" -://x.com "))
        assertFalse(isURLLike("  -x.com"))
        assertFalse(isURLLike("http://www-.com"))
        assertFalse(isURLLike("www.c-c-  "))
        assertFalse(isURLLike("3-3 "))

        // Valid IPv6 literals correctly recognized as valid.
        val validIPv6Literals =
            listOf(
                "[::]",
                "[::1]",
                "[1::]",
                "[1:2:3:4:5:6:7:8]",
                "[2001:db8::1.2.3.4]",
                "[::1]:8080",
            )

        validIPv6Literals.forEach { url ->
            assertTrue(isURLLike(url))
            assertTrue(isURLLike("$url/"))
            assertTrue(isURLLike("https://$url"))
            assertTrue(isURLLike("https://$url/"))
            assertTrue(isURLLike("https:$url"))
            assertTrue(isURLLike("https:$url/"))
            assertTrue(isURLLike("http://$url"))
            assertTrue(isURLLike("http://$url/"))
            assertTrue(isURLLike("http:$url"))
            assertTrue(isURLLike("http:$url/"))
        }

        // Invalid IPv6 literals correctly recognized as invalid.
        assertFalse(isURLLike("::1"))
        assertFalse(isURLLike(":::"))
        assertFalse(isURLLike("[[http://]]"))
        assertFalse(isURLLike("[[["))
        assertFalse(isURLLike("[[[:"))
        assertFalse(isURLLike("[[[:/"))
        assertFalse(isURLLike("http://]]]"))

        // Invalid IPv6 literals correctly recognized as something else.
        assertTrue(isURLLike("fe80::"))
        assertTrue(isURLLike("x:["))

        // Invalid IPv6 literals incorrectly recognized as valid.
        // We allow these for now, until bug 1685152 is fixed.
        assertTrue(isURLLike("[:::"))
        assertTrue(isURLLike("http://[::"))
        assertTrue(isURLLike("http://[::/path"))
        assertTrue(isURLLike("http://[::?query"))
        assertTrue(isURLLike("[[http://banana]]"))
        assertTrue(isURLLike("http://[[["))
        assertTrue(isURLLike("[[[::"))
        assertTrue(isURLLike("[[[::/"))
        assertTrue(isURLLike("http://[1.2.3]"))
        assertTrue(isURLLike("https://[1:2:3:4:5:6:7]/"))
        assertTrue(isURLLike("https://[1:2:3:4:5:6:7:8:9]/"))

        // Examples from issues
        assertTrue(isURLLike("https://abc--cba.com/")) // #7096
    }

    @Test
    fun `HTTP paths queries and fragments accept spaces without changing host classification`() {
        listOf(
                "http://example.com/a b",
                "https://example.com/?q=hello world",
                "https://example.com/#section one",
                "example.com/?q=hello world",
                "foo.com/a b?x",
                "a.com/b c/",
                "1.2.3.4/a b",
                "1.2.3/a b",
                "console.log/a b/",
                "example.com/a#section one",
                "127.0.0.1/a b",
                "localhost:8000/a b",
                "127.0.0.1:8000/a b",
                "[::1]:8000/a b",
                "example.com:8000/a b",
                "my.app:443/a b",
                "https://例え.テスト/日本 語?q=한 글#café au lait",
                "https://example.com/a%2Fb/%2520?q=a+b%2Bc d",
                "example.com/r?u=https://other.example/a b",
                "https://example.com/r?u=https://other.example/a b",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input))
                assertFalse(input, isSearchTerm(input))
            }
        listOf(
                "some ordinary words",
                "intranet/a b",
                "example.com/a b",
                "example.unknown/a b",
                "例え.テスト/日本 語",
                "node.js/express tutorial",
                "3.5/5 stars",
                "vue.js/nuxt setup",
                "user@example.com/a b",
                "user:pw@example.com/a b",
                "example.com some words",
                "mozilla.org foo",
                "https://exa mple.com/a",
                "https://example.com some words/a",
                "example.com some words?q=test",
                "example.com some words?u=https://other.example",
                "site:example.com/a b",
                "my.app:open data/a b",
                "tel:12345 67890",
                "javascript:alert('a b')",
                "data:text/plain,a b",
                "file:///a b",
                "https://example.com/a\tb",
                "https://example.com/a\nb",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input))
                assertTrue(input, isSearchTerm(input))
            }
    }

    @Test
    fun `a host that ends in a number but is not a valid IPv4 address is a search term`() {
        listOf(
                "gpt6.3",
                "v1.2",
                "python3.12",
                "gpt6.3:8080",
                "gpt6.3:",
                "gpt6.3/pricing",
                "gpt6.3.",
                "32.7",
                "3.5/5",
                "1.5?",
                "999.999.999.999",
                "256.1.1.1",
                "1.2.3.256",
                "1.2.3.4.5",
                "120.0.6099.109",
                "3.14.70000",
                "127.1",
                "127.1:8080",
                "10.1:3000",
                "release.0x10",
                "1.2.3.09",
                "0x7f.1",
                "0x7f.0.0.1",
                "u.ser@gpt6.3",
                "3-four.14.2019",
                "3-3.3",
                "1.2.3.0x",
                "0x/",
                "127.0x/",
                "user:pw@gpt6.3",
                "http://gpt6.3",
                "HTTP://GPT6.3",
                "https://999.999.999.999",
                "http://1.2.3.256",
                "ftp://gpt6.3",
                "ws://gpt6.3",
                "http://gpt6.3/",
                "http://gpt6.3:8080/x",
                "http://user@gpt6.3",
                "http://0x",
                "HTTPS://1.2.3.256/path",
                "http://1.2.3.0x",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input))
                assertTrue(input, isSearchTerm(input))
            }
    }

    @Test
    fun `a bracket after a host that is not an IPv6 address makes a search term`() {
        listOf("console.log[0]", "foo.bar[0]", "mozilla.org]", "http://example.com[0]", "user@foo.bar[0]").forEach {
            input ->
            assertFalse(input, isURLLike(input))
        }
        listOf("mozilla.org/a[0]", "mozilla.org?a[0]=1", "[::1]", "http://[::1]:8080/a").forEach { input ->
            assertTrue(input, isURLLike(input))
        }
    }

    @Test
    fun `any number of slashes after the scheme are read as two`() {
        listOf("http:///gpt6.3", "https:gpt6.3", "http:/gpt6.3", "HTTPS:user@gpt6.3", "ftp:gpt6.3").forEach { input ->
            assertFalse(input, isURLLike(input))
        }
        listOf(
                "https:mozilla.org",
                "https:/mozilla.org",
                "https:///mozilla.org",
                "https:console.log",
                "https:32.7",
                "http:8080",
                "http:localhost",
                "https:mozilla.org/a b",
                "https:///mozilla.org/a b",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input))
            }
        assertEquals("https://mozilla.org/a%20b", toNormalizedURL("https:mozilla.org/a b"))
        assertEquals("https://mozilla.org", toNormalizedURL("https:///mozilla.org"))
    }

    @Test
    fun `a backslash ends the host like a slash`() {
        listOf("gpt6.3\\path", "https://gpt6.3\\path").forEach { input ->
            assertFalse(input, isURLLike(input))
        }
        listOf("mozilla.org\\path", "192.168.1.1\\share", "https://example.com\\release.3").forEach { input ->
            assertTrue(input, isURLLike(input))
        }
    }

    @Test
    fun `a valid IPv4 address and a host that does not end in a number are URLs`() {
        listOf(
                "1.2.3",
                "3.14.2019",
                "1.2.3:8000",
                "1.2.3/foo",
                "127.1/admin#tab",
                "127.1/a?b=c",
                "127.1:8080/",
                "32.7/",
                "1.5/",
                "1.2/",
                "0x7f.0.0.1/",
                "1.2.3.011",
                "5.5.5",
                "192.168.0.1.",
                "u.ser@192.168.0.1",
                "1.2.3.4.com",
                "10.0.0.1.nip.io",
                "[::1]:8080",
                "[2001:db8::1.2.3.4]",
                "https://32.7",
                "https://32.7/",
                "https://1.2.3.4",
                "https://example.com/gpt6.3",
                "mailto:a@b.c",
                "mailto:user@gpt6.3",
                "sip:a@b.c",
                "about:config",
                "about:config:8000",
                "user:pw@example.com",
                "user:pw@intranet",
                "user:pw@192.168.0.1",
                "user:pw@localhost",
                "u:p@1.2",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input))
                assertFalse(input, isSearchTerm(input))
            }
    }

    @Test
    fun `localhost and a host followed by a slash are URLs`() {
        listOf(
                "localhost",
                "LOCALHOST",
                "localhost:3000",
                "localhost/x",
                "localhost.",
                "localhost:3000/path",
                "foo.localhost",
                "intranet/",
                "intranet/page/",
                "a/",
                "hello/",
                "my_host/",
                "münchen/",
                "1/",
                "2024/",
                "1/2/",
                "0/",
                "32/",
                "user@localhost",
                "admin@192.168.1.1",
                "localhost/a b",
                "intranet/a b/",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input))
                assertFalse(input, isSearchTerm(input))
            }
    }

    @Test
    fun `a host without a slash and an empty port are search terms`() {
        listOf(
                "intranet",
                "intranet/page",
                "hello world/",
                "intranet/ x",
                "localhost/a\tb",
                "c++/",
                "localhost:",
                "http:/",
                "https:/",
                "foo:/",
                "intranet:/",
                "user@intranet",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input))
                assertTrue(input, isSearchTerm(input))
            }
    }

    @Test
    fun `text whose suffix is unknown and an email address are search terms`() {
        listOf(
                "console.log",
                "console.log/path",
                "console.log/a?b",
                "console.log/a#b",
                "console.log:8080",
                "console.log:",
                "console.log?x",
                "Console.Log",
                "index.html",
                "node.js",
                "myserver.lan",
                "www.console.log",
                "a.b.c",
                "foo.xx",
                "1.2.3.4abc",
                "u.ser@console.log",
                "wiki.corp",
                "wiki.corp/team/Onboarding",
                "user:pw@console.log",
                "user:pw@console.log/x",
                "u:p@console.log:8080",
                "user@example.com",
                "word@domain.com",
                "u.ser@example.com",
                "U.SER@EXAMPLE.COM",
                "console.log/a b",
                "example.unknown/a b",
                "node.js/express tutorial",
                "vue.js/nuxt setup",
                "例え.テスト/日本 語",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input, hasKnownSuffix))
            }
    }

    @Test
    fun `text whose suffix is known or that has a slash, a trailing dot or a local suffix is a URL`() {
        listOf(
                "console.log/",
                "myserver.lan/",
                "foo.unknowntld/",
                "console.log.",
                "printer.local",
                "x.internal",
                "a.test",
                "b.example",
                "c.invalid",
                "README.md",
                "main.py",
                "foo.bar",
                "foo.co.uk",
                "MOZILLA.ORG",
                "münchen.de",
                "пример.рф",
                "www.mozilla",
                "www.intranet",
                "user:pw@console.log/",
                "foo.ck",
                "u.ser@192.168.0.1",
                "u.ser@ı.com",
                "foo.com/a b",
                "example.com/ a",
                "mozilla.org\\a b",
                "münchen.de:8080/a b",
                "foo_bar.com:80/a b",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input, hasKnownSuffix))
            }
    }

    @Test
    fun `a user name before the host does not change whether text is a URL or a search term`() {
        listOf(
                "user@example.com/path",
                "user@example.com/path?q=1#f",
                "user@example.com:8080",
                "user@example.com?q=1",
                "user@example.com#f",
                "user@example.com/a b",
                "user@example.com:8080/a b",
                "mozilla.org\\user@example.com",
                "user@sub.example.com/path",
                "user@EXAMPLE.COM/path",
                "user@example.com/path/to/page.html",
                "a.b@c.com/p",
                "user@intranet/",
                "user@intranet/p?q=1",
                "user@intranet/p#f",
                "user@intranet/a b?q",
                "user@console.log.",
                "user:pw@example.com/a b",
                "user:pw@example.com:8080/a b",
                "user:pw@intranet/a b",
                "user:pw@example.com/a b?x",
                "intranet/p?q=1",
                "intranet/p#f",
                "intranet/p?q=1#f",
                "intranet/?q",
                "intranet/#f",
                "intranet/a b?q",
                "a/p?q=1",
                "a/b#f",
                "me@münchen.de/ x",
                "user@[::1]",
                "user@[::1]/a b",
                "user:pw@[::1]/a b",
                "user:pw@[::1]:8080/a b",
            )
            .forEach { input ->
                assertTrue(input, isURLLike(input, hasKnownSuffix))
            }
        listOf(
                "u.ser@intranet",
                "u.ser@intranet/p",
                "u.ser@intranet:8080",
                "user@intranet:8080",
                "user@intranet:8080?q",
                "u.ser@intranet?q=1/p",
                "u.ser@example.com.",
                "intranet/path",
                "user@intranet/path",
                "user@intranet?q=1",
                "x@y.zz/p",
                "intranet?q=1/p",
                "contact john@gmail.com",
                "send to bob@mozilla.org",
                "email me at user@example.com",
                "what is user@example.com/path",
                "x y@localhost",
                "foo bar@192.168.1.1",
                "user@ example.com",
                "user@ example.com/a b",
                "domain\\user@example.com",
                "domain\\user@localhost",
                "corp.domain\\user@example.com",
                "ssh root@localhost",
                "install lodash@4.17.21",
                "foo\tbar@localhost",
                "open user@intranet/",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input, hasKnownSuffix))
            }
    }

    @Test
    fun `an email address is a search term also without a suffix check`() {
        listOf(
                "user@example.com",
                "u.ser@example.com",
                "john.doe@gmail.com",
                "1.2.3#tag@example.com",
                "1.2.3.4/x@example.com",
            )
            .forEach { input ->
                assertFalse(input, isURLLike(input))
                assertFalse(input, isURLLike(input, hasKnownSuffix))
                assertTrue(input, isSearchTerm(input))
            }
        assertTrue(isURLLike("user@1.2.3.4"))
        assertTrue(isURLLike("user@1.2.3.4", hasKnownSuffix))
    }

    @Test
    fun isSearchTerm() {
        assertTrue(isSearchTerm("inurl:mozilla.org advanced search"))
        assertTrue(isSearchTerm("sf: help"))
        assertTrue(isSearchTerm("mozilla./~"))
        assertTrue(isSearchTerm("cnn.com politics"))

        assertFalse(isSearchTerm("about:config"))
        assertFalse(isSearchTerm("about:config:8000"))
        assertFalse(isSearchTerm("file:///home/user/myfile.html"))
        assertFalse(isSearchTerm("file://////////////home//user/myfile.html"))
        assertFalse(isSearchTerm("file://C:\\Users\\user\\myfile.html"))
        assertFalse(isSearchTerm("http://192.168.255.255"))
        assertFalse(isSearchTerm("link.unknown"))
        // A host that ends in a number must be a valid IPv4 address, as in the URL standard
        // (EndsInANumber in netwerk/base/IPv4Parser.cpp).
        assertFalse(isSearchTerm("3.14.2019"))
        assertTrue(isSearchTerm("3-four.14.2019"))
        assertTrue(isSearchTerm("3-3.3"))
        assertFalse(isSearchTerm(" cnn.com "))
        assertFalse(isSearchTerm(" cnn.com"))
        assertFalse(isSearchTerm("cnn.com "))
        assertFalse(isSearchTerm("my-domain.com"))
        assertFalse(isSearchTerm("camp-firefox.de"))
        assertFalse(isSearchTerm("http://my-domain.com"))
        assertFalse(isSearchTerm("mozilla.com/~userdir"))
        assertFalse(isSearchTerm("http://faß.de//"))
        assertFalse(isSearchTerm("cnn.cơḿ"))
        assertFalse(isSearchTerm("cnn.çơḿ"))

        // Examples from the code comments:
        assertFalse(isSearchTerm("c-c.com"))
        assertFalse(isSearchTerm("c-c-c-c.c-c-c"))
        assertFalse(isSearchTerm("c-http://c.com"))
        assertFalse(isSearchTerm("about-mozilla:mozilla"))
        assertFalse(isSearchTerm("c-http.d-x"))
        assertFalse(isSearchTerm("www.c.-"))
        assertFalse(isSearchTerm("www.c-c.-"))

        assertTrue(isSearchTerm(" -://x.com "))
        assertTrue(isSearchTerm("  -x.com"))
        assertTrue(isSearchTerm("http://www-.com"))
        assertTrue(isSearchTerm("www.c-c-  "))
        assertTrue(isSearchTerm("3-3 "))

        // Examples from issues
        assertFalse(isSearchTerm("https://abc--cba.com/")) // #7096
    }

    @Test
    fun stripUrlSchemeUrlWithHttps() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("https://mozilla.com")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripTrailingSlash() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("mozilla.com/")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSchemeUrlWithHttpsAndTrailingSlash() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("https://mozilla.com/")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSchemeUrlWithHttp() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("http://mozilla.com")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSubdomainUrlWithHttps() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("https://www.mozilla.com")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSubdomainUrlWithHttp() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("http://www.mozilla.com")
        assertEquals("mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSchemeUrlWithHttpsFollowedByHttp() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("https://http://mozilla.com")
        assertEquals("http://mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSchemeUrlWithHttpFollowedByHttps() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("http://https://mozilla.com")
        assertEquals("https://mozilla.com", testDisplayUrl)
    }

    @Test
    fun stripUrlSchemeAndSubdomainUrlNoMatch() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("zzz://www.mozillahttp://.com")
        assertEquals("zzz://www.mozillahttp://.com", testDisplayUrl)
    }

    @Test
    fun toDisplayUrlDoesNotAddImplicitDirectionalMarks() {
        val testDisplayUrl = UrlStringUtils.toDisplayUrl("http://ختار.ار/www.mozilla.org/1")
        assertEquals("ختار.ار/www.mozilla.org/1", testDisplayUrl)
    }

    @Test
    fun toDisplayUrlHandlesBlankStrings() {
        assertEquals("", UrlStringUtils.toDisplayUrl(""))

        assertEquals("  ", UrlStringUtils.toDisplayUrl("  "))
    }

    @Test
    fun isHttpOrHttpsUrl() {
        assertFalse(UrlStringUtils.isHttpOrHttps(""))
        assertFalse(UrlStringUtils.isHttpOrHttps("     "))
        assertFalse(UrlStringUtils.isHttpOrHttps("mozilla.org"))
        assertFalse(UrlStringUtils.isHttpOrHttps("httpstrf://example.org"))
        assertTrue(UrlStringUtils.isHttpOrHttps("https://www.mozilla.org"))
        assertTrue(UrlStringUtils.isHttpOrHttps("http://example.org"))
        assertTrue(UrlStringUtils.isHttpOrHttps("http://192.168.0.1"))
    }

    @Test
    fun isValidSearchQueryUrl() {
        assertTrue(UrlStringUtils.isValidSearchQueryUrl("https://example.com/search/?q=%s"))
        assertTrue(UrlStringUtils.isValidSearchQueryUrl("http://example.com/search/?q=%s"))
        assertTrue(UrlStringUtils.isValidSearchQueryUrl("http-test-site.com/search/?q=%s"))
        assertFalse(UrlStringUtils.isValidSearchQueryUrl("httpss://example.com/search/?q=%s"))
        assertTrue(UrlStringUtils.isValidSearchQueryUrl("example.com/search/?q=%s"))
        assertTrue(UrlStringUtils.isValidSearchQueryUrl(" example.com/search/?q=%s "))
        assertFalse(UrlStringUtils.isValidSearchQueryUrl("htps://example.com/search/?q=%s"))
    }

    @Test
    fun losslessFormattingMatchesFirefoxDesktopReferenceOutputs() {
        val stream = requireNotNull(javaClass.getResourceAsStream("/url-editing/firefox-desktop.tsv"))
        stream.bufferedReader().useLines { lines ->
            lines
                .filter { it.isNotEmpty() && !it.startsWith('#') }
                .forEach { line ->
                    val (source, expected) = line.split('\t')
                    assertEquals(source, expected, toLosslessEditableUrl(source))
                    assertEquals(source, expected.replace(" ", "%20"), toLosslessDisplayUrl(source))
                }
        }
    }

    @Test
    fun losslessFormattingKeepsDelimitersNestedEscapesAndPlusSigns() {
        listOf("/a%5Cb", "?next=https%3A%2F%2Fother.example%2Fa%3Fx%3D1%26y%3D2").forEach { suffix ->
            val url = "https://example.com$suffix"
            assertEquals(url, toLosslessEditableUrl(url))
        }
        val nestedEscape = toLosslessEditableUrl("https://example.com/%25%33%42")
        assertEquals("https://example.com/%253B", nestedEscape)
        assertEquals(nestedEscape, toLosslessEditableUrl(nestedEscape))
        assertEquals(
            "https://example.com/a+b?q=a+b%2Bc d",
            toLosslessEditableUrl("https://example.com/a+b?q=a+b%2Bc%20d"),
        )
    }

    @Test
    fun losslessFormattingEncodesLiteralInvisibleCharactersButKeepsJoiners() {
        assertEquals("https://example.com/a%20%20 b%20", toLosslessEditableUrl("https://example.com/a   b "))
        assertEquals(
            "https://example.com/a%E2%80%AEb%F0%9F%9B%A1",
            toLosslessEditableUrl("https://example.com/a\u202Eb\uD83D\uDEE1"),
        )
        assertEquals(
            "https://example.com/a\u200Cb\u200Dc",
            toLosslessEditableUrl("https://example.com/a%E2%80%8Cb%E2%80%8Dc"),
        )
    }

    @Test
    // Fake credentials in a URL the test formats.
    @SuppressLint("AuthLeak")
    fun losslessFormattingNeverChangesAnAuthorityOrANonHttpUrl() {
        listOf("about:reader?url=https%3A%2F%2Fexample.com", "data:text/plain,%41", "javascript:%41").forEach {
            assertEquals(it, toLosslessEditableUrl(it))
        }
        assertEquals("https://example.com", toLosslessEditableUrl("https://example.com"))
        assertEquals(
            "https://%41:%42@xn--e1afmkfd.xn--p1ai/A",
            toLosslessEditableUrl("https://%41:%42@xn--e1afmkfd.xn--p1ai/%41"),
        )
    }

    @Test
    // Fake credentials in a URL the test formats.
    @SuppressLint("AuthLeak")
    fun losslessFormattingOnlyGuardsOnNestedReservedEscapesInTheTail() {
        assertEquals(
            "https://%2540:%252F@example.com/A",
            toLosslessEditableUrl("https://%2540:%252F@example.com/%41"),
        )
        assertEquals(
            "https://%2540@example.com/%252F/%41",
            toLosslessEditableUrl("https://%2540@example.com/%252F/%41"),
        )
    }

    @Test
    fun toDisplayUrlAppliesLosslessFormattingAndKeepsSpans() {
        assertEquals(
            "example.com/тест%20file",
            UrlStringUtils.toDisplayUrl("https://example.com/%D1%82%D0%B5%D1%81%D1%82%20file").toString(),
        )

        val marked = SpannableString("https://example.com/%D1%82%D0%B5%D1%81%D1%82")
        val span = Any()
        marked.setSpan(span, "https://".length, "https://example.com".length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)

        val displayed = UrlStringUtils.toDisplayUrl(marked)
        assertEquals("example.com/тест", displayed.toString())
        val spanned = displayed as Spanned
        assertEquals(0, spanned.getSpanStart(span))
        assertEquals("example.com".length, spanned.getSpanEnd(span))
    }
}
