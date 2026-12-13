package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Test

class DiagnosticStorageTargetsTest {
    @Test fun parsesEscapedUsbMountAndReadOnlyFlag() {
        val mount = DiagnosticStorageTargets.parseMount("/dev/block/vold/8:1 /mnt/usb/My\\040Disk vfat ro,nosuid,nodev 0 0")!!
        assertEquals("/mnt/usb/My Disk", mount.path)
        assertTrue(mount.readOnly)
        assertTrue(DiagnosticStorageTargets.isSharedStorageMount(mount))
    }

    @Test fun acceptsOemUsbAndAndroidVolumeRootsWithoutFixedUsbName() {
        for (path in listOf(
            "/storage/1234-ABCD",
            "/mnt/udisk1",
            "/mnt/usb_storage/USB_DISK0",
            "/mnt/usb_storage/USB_DISK0/udisk0",
            "/mnt/media_rw/ABCD",
            "/udisk",
            "/udisk1",
        )) {
            val mount = DiagnosticStorageTargets.parseMount("/dev/block/vold/8:1 $path vfat rw 0 0")!!
            assertTrue(path, DiagnosticStorageTargets.isSharedStorageMount(mount))
            assertFalse(mount.readOnly)
        }
        val ntfsMount = DiagnosticStorageTargets.parseMount("/dev/block/sda1 /mnt/usbhost/Storage01 ntfs-3g rw 0 0")!!
        assertTrue(DiagnosticStorageTargets.isSharedStorageMount(ntfsMount))
    }

    @Test fun ordersUserAccessibleExternalUsbBeforeMediaRwAndPrimary() {
        val mediaRw = DiagnosticStorageTargets.Target(java.io.File("/mnt/media_rw/usb0"), primary = false, readOnly = false, identity = "dev|/mnt/media_rw/usb0|vfat")
        val primary = DiagnosticStorageTargets.Target(java.io.File("/storage/emulated/0"), primary = true, readOnly = false, identity = "dev|/storage/emulated/0|fuse")
        val usb = DiagnosticStorageTargets.Target(java.io.File("/storage/udisk0"), primary = false, readOnly = false, identity = "dev|/storage/udisk0|vfat")
        val roUsb = DiagnosticStorageTargets.Target(java.io.File("/storage/udisk1"), primary = false, readOnly = true, identity = "dev|/storage/udisk1|vfat")

        val ordered = DiagnosticStorageTargets.orderForDisplay(listOf(primary, mediaRw, roUsb, usb))
        assertEquals(listOf(usb, mediaRw, roUsb, primary), ordered)
    }

    @Test fun excludesSystemAndInternalRuntimeAliases() {
        for (path in listOf("/system", "/data", "/mnt/asec/pkg", "/mnt/runtime/write/ABCD", "/storage/emulated/0", "/storage/self")) {
            val mount = DiagnosticStorageTargets.parseMount("/dev/block/test $path ext4 rw 0 0")!!
            assertFalse(path, DiagnosticStorageTargets.isSharedStorageMount(mount))
        }
        assertNull(DiagnosticStorageTargets.parseMount("malformed"))
    }
}
