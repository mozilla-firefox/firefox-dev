/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.support.ktx.kotlin

import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.lib.publicsuffixlist.PublicSuffixList
import mozilla.components.support.ktx.helpers.ShadowInetAddresses
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Tests comparing whether Android and desktop search for or load the same input, both where they agree and where they
 * differ on purpose.
 */
@RunWith(AndroidJUnit4::class)
@Config(shadows = [ShadowInetAddresses::class])
class AddressBarInputsTest {

    private val publicSuffixList = PublicSuffixList(testContext)

    private val opensOnDesktopAndHere =
        listOf(
            "1.2.3",
            "1.2.3:8000",
            "1.2.3/foo",
            "127.1:8080/",
            "127.1/admin#tab",
            "127.1/a?b=c",
            "1.2/",
            "192.168.0.1.",
            "192.168.0.1:8080/a",
            "u.ser@192.168.0.1",
            "https://32.7",
            "http://32.7/",
            "1.2.3.4.com",
            "[::1]:8080",
            "localhost",
            "localhost:3000",
            "localhost/x",
            "localhost.",
            "localhost:3000/path",
            "a.test",
            "foo.localhost:8080",
            "a/",
            "intranet/page/",
            "x:1",
            "intranet:8080/",
            "my_host/",
            "foo_bar.com",
            "console.log/",
            "console.log.",
            "foo.ck",
            "foo.com/a b",
            "localhost:3000/a b",
            "about:config",
            "about:config:8000",
            "file:///tmp/x",
            "sip:a@b.c",
            "data:text/plain,hi",
            "file://gpt6.3",
            "0/",
            "1/2/",
            "www.mozilla",
            "www.ck",
            "foo:bar@baz.com",
            "user:pw@intranet",
            "user:pw@192.168.0.1",
            "user:pw@localhost",
            "admin@192.168.1.1",
            "http://user@example.com",
            "http://console.log",
            "http://1.2.3",
            "foo.com/a b?x",
            "foo.com/a b#x",
            "1.2.3/a b",
            "https://example.com/gpt6.3",
            "u:p@1.2",
            "a.com/b c/",
            "localhost/a b",
            "my.app:443/a b",
            "[::1]:8000/a b",
            "user@localhost",
            "intranet/a b/",
            "console.log/a b/",
            "admin@192.168.1.1/a b",
            "http://localhost/a b",
            "user@example.com/",
            "u@x.io/x//y",
            "me@x.io?y",
            "me@x.io#z",
            "me@x.io:80",
            "user@example.com:8080/x",
            "me@foo.bar/ x",
            "user@console.log.",
            "x:y@sub.domain.org/ x",
            "user:pw@a/ a",
            "a/?q",
            "a/#f",
            "a/a b?q",
            "user@example.com/p?q=1#f",
            "user:pw@example.com:8080/a b",
            "x:y@x.io/x?y z",
            "user@example.com:8080/a b",
            "a/p?q=1#f",
            "a/a b#f",
            "user@a/?q",
            "user@a/#f",
            "user@a/p?q=1#f",
            "user@a:8080/p?q",
            "user@a/a b?q",
            "user@a/a b#f",
            "me@foo.bar/x?y",
            "user@example.com/#f",
            "me@a.b.c.d.com:80/x?y",
            "user@example.com:8080?q",
            "user@example.com/a b?q",
            "user@example.com/a b#f",
            "x:y@a-b/x?y z",
            "user:pw@a/a b#f",
            "user:pw@example.com/a b#f",
            "me@10.1/x?y",
            "me@10.1/x#z",
            "me@0x7f.1/x?y z",
            "me@0x7f.1:80/x?y",
            "x:y@10.1/x y",
            "x:y@0x7f.1/x?y z",
            "x:y@münchen.de/x?y z",
            "u@x.io//x",
            "u@x.io.:80",
            "u@x.io.:80/x",
            "u@x.io:80//x",
            "u@x.io.//x",
            "u@x.io//x?y",
            "u@a//x?y",
            "u@console.log.:80",
            "u@console.log.:80/x",
            "u@console.log.//x",
            "user:pw@[::1]/a b",
            "user:pw@[::1]:8080/a b",
            "user@[::1]/a b",
            "user@[::1]",
            "[::1]/a b",
            "user@intranet/",
            "user:pw@example.com:8080",
            "a.b@c.com/p",
            "1/2 cup in ml?",
            "mozilla.org\\a b",
            "corp.example\\alice@example.com",
            "https://example.com\\release.3",
            "https:mozilla.org/a b",
            "https:32.7",
        )

    private val searchedOnDesktopAndHere =
        listOf(
            "v1.2",
            "gpt6.3:8080",
            "gpt6.3/pricing",
            "gpt6.3.",
            " gpt6.3 ",
            "5.5",
            "3.5/5",
            "1.5?",
            "1.2.3.09",
            "10.1:3000",
            "1.2.3.4abc",
            "user@gpt6.3",
            "user@gpt6.3/",
            "http://gpt6.3",
            "v1.2/",
            "a.b.c",
            "intranet",
            "intranet/page",
            "hello world/",
            "console.log/path",
            "console.log/a?b",
            "console.log/a#b",
            "console.log:8080",
            "console.log?x",
            "user@console.log",
            "a:b@c.d",
            "foo.com a",
            "intranet/ x",
            "console.log/a b?c",
            "0x/",
            "localhost:",
            "foo:/",
            "gpt6.3:",
            "console.log:",
            "u.ser@gpt6.3",
            "u.ser@console.log",
            "user:pw@console.log/x",
            "user@intranet",
            "http://1.2.3.0x",
            "ws://gpt6.3",
            "http://gpt6.3:8080/x",
            "http://gpt6.3/",
            "http://0x",
            "HTTPS://1.2.3.256/path",
            "user:pw@gpt6.3",
            "u:p@console.log:8080",
            "console.log/a b",
            "3.5/5 stars",
            "some ordinary words",
            "word@domain.com",
            "u.ser@example.com",
            " user@example.com ",
            "user@example.com.",
            "domain\\user@example.com/path",
            "user@intranet/path",
            "foo@bar",
            "support@mozilla.org help",
            "lodash@4.17.21 install",
            "u.ser@example.com.",
            "u.ser@intranet",
            "u.ser@a/p",
            "a.b@my-host?y",
            "a.b@a-b#z",
            "a.b@a-b:80",
            "u.ser@intranet:8080/x",
            "a.b@my-host.",
            "u.ser@a/ a",
            "u.ser@a:8080?q",
            "a.b@host_name/x",
            "a.b@host_name.",
            "domain\\user@localhost",
            "user@ example.com",
            "user@ example.com/a b",
            "x y@localhost",
            "a b@intranet/",
            "foo\tbar@localhost",
            "john smith@example.com/path",
            "user name@example.com:8080",
            "a user@intranet?",
            "a example.com",
            "a example.com?",
            "a example.com/path",
            "a example.com/path now",
            "a example.com/path?",
            "a 1.2.3",
            "a 1.2.3?",
            "a localhost?",
            "a intranet/ now",
            "a intranet/?",
            "a http://example.com?",
            "a user@example.com/p?q=1",
            "a user@example.com/p?q=1 now",
            "a intranet/p?q=1 now",
            "x:y 1.2.3",
            "x:y 1.2.3?",
            "x:y example.com/path",
            "x:y intranet/ now",
            "x:y intranet/?",
            "x:y intranet/",
            "x:y http://example.com",
            "x:y http://example.com?",
            "x:y intranet/p?q=1 now",
            "a/b@c",
            "a/b@example.com",
            "user@intranet?q=1",
            "x@y.zz/p",
            "console.log[0]",
            "corp.domain\\user@example.com",
            "https://gpt6.3\\path",
            "http:///gpt6.3",
            "https:gpt6.3",
            "1.2.3#tag@example.com",
        )

    // Desktop asks the operating system whether an app handles the scheme and searches when none does.
    // Firefox for Android relies on the app links feature for handling schemes.
    private val openedHereAndSearchedOnDesktop =
        listOf(
            "foo:bar",
            "a:b",
            "a:b/c",
            "mozilla:thing",
            "foo://gpt6.3",
            "xmpp:a@b.c",
            "intent://x",
            "market://details?id=x",
            "spotify:track:1",
            "geo:1,2",
        )

    // Desktop opens `tel:` through the operating system.
    // Firefox for Android searches a tab inside a host on purpose.
    private val searchedHereAndOpenedOnDesktop =
        listOf(
            "tel:+123",
            "localhost/a\tb",
        )

    @Test
    fun `text that opens in the desktop address bar opens`() {
        assertEquals(emptyList<String>(), opensOnDesktopAndHere.filterNot { it.isUrl(publicSuffixList) })
    }

    @Test
    fun `text that is searched in the desktop address bar is searched`() {
        assertEquals(emptyList<String>(), searchedOnDesktopAndHere.filter { it.isUrl(publicSuffixList) })
    }

    @Test
    fun `scheme-like text that desktop searches unless the system has an app for the scheme opens`() {
        assertEquals(emptyList<String>(), openedHereAndSearchedOnDesktop.filterNot { it.isUrl(publicSuffixList) })
    }

    @Test
    fun `a tel link and text with a tab that desktop opens are searched`() {
        assertEquals(emptyList<String>(), searchedHereAndOpenedOnDesktop.filter { it.isUrl(publicSuffixList) })
    }

    @Test
    fun `names with accents or non-Latin letters under a known suffix have a known suffix`() {
        // Not in the first list: isUrl needs the Unicode regex flag that only support-utils tests can set.
        val names = listOf("münchen.de", "пример.рф", "例え.jp")
        assertEquals(emptyList<String>(), names.filterNot { publicSuffixList.hasKnownSuffix(it) })
    }
}
