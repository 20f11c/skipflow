package com.skipflow.app.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import com.skipflow.app.R
import java.io.OutputStream

/**
 * 赞赏（微信赞赏码）相关操作。
 *
 * 二维码是打包进 App 的资源（R.drawable.wechat_reward），不通过 URL 拉取 ——
 * 一是离线可用，二是避免换域名/被墙后赞赏入口失效。
 *
 * 关于「点按钮直接跳微信扫码」：
 * Android 没有公开 API 能让微信立刻对指定图片启动扫码识别。微信的「扫一扫」
 * 要么用相机实时取流，要么从系统分享/相册选图。所以这里给两条最接近的路：
 * 1. [share] 把二维码通过系统分享发出去，用户在分享面板里选微信，
 *    发给「文件传输助手」或直接点开就能识别；
 * 2. [saveToGallery] 存到相册，用户打开微信「扫一扫 → 相册」选它识别。
 * 两条都由用户点确认，不假装能一键完成。
 */
object Reward {

    const val WECHAT_PACKAGE = "com.tencent.mm"
    private const val FILE_NAME = "skipflow-wechat-reward.png"

    /** 从资源解码二维码。 */
    private fun bitmap(ctx: Context): Bitmap? =
        BitmapFactory.decodeResource(ctx.resources, R.drawable.wechat_reward)

    /**
     * 保存二维码到公共相册（MediaStore），返回是否成功。
     *
     * Android 10+ 用 MediaStore 写 Pictures，不需要 WRITE_EXTERNAL_STORAGE；
     * 9 及以下需要该权限（Manifest 已按 maxSdkVersion=28 声明）。
     */
    fun saveToGallery(ctx: Context): Boolean {
        val bmp = bitmap(ctx) ?: return false
        return runCatching {
            val resolver = ctx.contentResolver
            var uri: Uri? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, FILE_NAME)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/skipflow",
                    )
                }
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES,
                )
                val folder = java.io.File(dir, "skipflow").apply { mkdirs() }
                val f = java.io.File(folder, FILE_NAME)
                java.io.FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                // 通知媒体库扫描，图库里才能立刻看到
                val scan = Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(f))
                ctx.sendBroadcast(scan)
                return true
            }
            val out: OutputStream = resolver.openOutputStream(uri ?: return false) ?: return false
            out.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            true
        }.getOrDefault(false)
    }

    /**
     * 通过系统分享面板发出二维码。
     *
     * 用户在面板里选微信即可识别：发给自己/文件传输助手后点开图片，
     * 长按「识别图中二维码」；或直接分享给好友。
     */
    fun share(ctx: Context) {
        val uri = cacheUri(ctx)
        if (uri == null) {
            Toast.makeText(ctx, "二维码准备失败", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "用微信扫一扫识别，支持一下 SkipFlow 😊")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "把赞赏码发到（选微信）")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            ctx.startActivity(chooser)
        }.onFailure {
            Toast.makeText(ctx, "没有可分享的应用", Toast.LENGTH_SHORT).show()
        }
    }

    /** 把资源写成缓存文件并返回 content:// URI，供系统分享使用。 */
    private fun cacheUri(ctx: Context): Uri? = runCatching {
        val bmp = bitmap(ctx) ?: return null
        val dir = java.io.File(ctx.cacheDir, "reward").apply { mkdirs() }
        val f = java.io.File(dir, FILE_NAME)
        java.io.FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        androidx.core.content.FileProvider.getUriForFile(
            ctx.applicationContext, "${ctx.packageName}.fileprovider", f,
        )
    }.getOrNull()

    /** 微信是否安装（仅用于界面上提示，不强制）。 */
    fun isWechatInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(WECHAT_PACKAGE, 0) != null
    }.getOrDefault(false)
}
