package com.home.umbra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageCsvTest {
    @Test fun missingListIsEmpty() {
        assertEquals(emptySet<String>(), PackageCsv.parse(null))
        assertEquals(emptySet<String>(), PackageCsv.parse(""))
    }

    @Test fun keepsOtherAppsWhenEditing() {
        val list = PackageCsv.parse("com.b.app,com.a.app")
        assertEquals("com.a.app,com.b.app,com.wallapop", PackageCsv.format(list + "com.wallapop"))
        assertEquals("com.a.app", PackageCsv.format(list - "com.b.app"))
    }

    @Test fun rejectsAnythingThatIsNotAPackage() {
        assertTrue(PackageCsv.isPackage("com.amazon.mShop.android.shopping"))
        assertTrue(PackageCsv.isPackage("android"))
        listOf("", "com.a,com.b", "a b", "--user", "com.a;reboot", ".com", "com..a").forEach { assertFalse(it, PackageCsv.isPackage(it)) }
    }
}
