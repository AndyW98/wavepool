package app.stillwater.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

internal class AndroidUpdates(context: Context) {
    private val context = context.applicationContext
    private val packages = this.context.packageManager
    private val name = this.context.packageName

    @Suppress("DEPRECATION")
    private val signingFlags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    fun installed(): ApkIdentity = packages.getPackageInfo(name, signingFlags).identity()

    @Suppress("DEPRECATION")
    fun inspect(apk: File): ApkIdentity? = packages.getPackageArchiveInfo(apk.path, signingFlags)?.identity()

    @Suppress("DEPRECATION")
    fun usesStoreOrPolicy(): Boolean {
        val sourceInfo = if (Build.VERSION.SDK_INT >= 30) try {
            packages.getInstallSourceInfo(name)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } else null
        if (Build.VERSION.SDK_INT >= 33 && sourceInfo?.packageSource == PackageInstaller.PACKAGE_SOURCE_STORE) return true
        val source = if (Build.VERSION.SDK_INT >= 30) sourceInfo?.installingPackageName else packages.getInstallerPackageName(name)
        val users = context.getSystemService(UserManager::class.java)
        return source in STORE_INSTALLERS || users?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == true ||
            users?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) == true ||
            users?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) == true
    }

    fun installIntent(apk: File): Intent {
        if (usesStoreOrPolicy()) throw UpdateException("Use the store or device administrator that installed Wave Pool.")
        if (!apk.isFile || apk.canonicalFile.parentFile != File(context.cacheDir, "stillwater-updates").canonicalFile) {
            throw UpdateException("The update file is missing. Download it again.")
        }
        if (!packages.canRequestPackageInstalls()) {
            return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", name, null))
        }
        return Intent(Intent.ACTION_VIEW).setDataAndType(
            FileProvider.getUriForFile(context, "$name.updates", apk), "application/vnd.android.package-archive",
        ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): ApkIdentity {
        val certificates = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val signers = certificates.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
        return ApkIdentity(packageName, versionName.orEmpty(), PackageInfoCompat.getLongVersionCode(this), signers)
    }

    private companion object {
        val STORE_INSTALLERS = setOf(
            "com.android.vending", "com.amazon.venezia", "com.huawei.appmarket", "com.sec.android.app.samsungapps",
            "org.fdroid.fdroid", "com.aurora.store", "com.android.managedprovisioning",
        )
    }
}

/** Keeps the installer's URI grants separate from library sharing. */
class UpdatePackageProvider : FileProvider()
