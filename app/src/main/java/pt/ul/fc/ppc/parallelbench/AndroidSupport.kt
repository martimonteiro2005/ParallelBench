package pt.ul.fc.ppc.parallelbench

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import pt.ul.fc.ppc.parallelbench.core.EnvProbe
import pt.ul.fc.ppc.parallelbench.core.Image
import pt.ul.fc.ppc.parallelbench.core.ImageCodec
import java.io.ByteArrayOutputStream
import java.io.File

/** Codec real do Android: BitmapFactory para descodificar, Bitmap.compress para codificar. */
class AndroidImageCodec(
    private val format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
    private val quality: Int = 90,
) : ImageCodec {
    override val name: String = if (format == Bitmap.CompressFormat.PNG) "png" else "jpg$quality"

    override fun decode(bytes: ByteArray): Image {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw IllegalStateException("decode falhou")
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val img = Image(bmp.width, bmp.height, px)
        bmp.recycle()
        return img
    }

    override fun encode(image: Image): ByteArray {
        val bmp = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(image.argb, 0, image.width, 0, 0, image.width, image.height)
        val bos = ByteArrayOutputStream(image.width * image.height / 2)
        check(bmp.compress(format, quality, bos)) { "encode falhou" }
        bmp.recycle()
        return bos.toByteArray()
    }
}

/** Leituras reais do ambiente (só regista o que o sistema efetivamente fornece). */
class AndroidEnvProbe(private val context: Context) : EnvProbe {
    override fun batteryTempC(): Double? {
        val i: Intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10.0
    }

    override fun thermalStatus(): Int? =
        if (Build.VERSION.SDK_INT >= 29) {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        } else null
}

/** Tem de coincidir com "coroutines" em gradle/libs.versions.toml. */
const val COROUTINES_VERSION = "1.9.0"

object DeviceInfo {
    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun isProbablyEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") || Build.FINGERPRINT.contains("emulator") ||
            Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu") ||
            Build.MODEL.contains("sdk_gphone") || Build.PRODUCT.contains("sdk")

    /** Lê um ficheiro de /sys se for legível; caso contrário devolve "NA" (não inventa valores). */
    private fun readSys(path: String): String = try {
        File(path).readText().trim()
    } catch (e: Exception) {
        "NA"
    }

    /** Metadados do dispositivo e da execução, em formato chave=valor. */
    fun collect(context: Context, extra: Map<String, String>): String {
        val pm = context.packageManager
        val pInfo = pm.getPackageInfo(context.packageName, 0)
        val cores = Runtime.getRuntime().availableProcessors()
        val sb = StringBuilder()
        fun kv(k: String, v: Any?) { sb.append(k).append('=').append(v ?: "NA").append('\n') }
        kv("manufacturer", Build.MANUFACTURER)
        kv("model", Build.MODEL)
        kv("device", Build.DEVICE)
        kv("hardware", Build.HARDWARE)
        kv("board", Build.BOARD)
        if (Build.VERSION.SDK_INT >= 31) { kv("soc_manufacturer", Build.SOC_MANUFACTURER); kv("soc_model", Build.SOC_MODEL) }
        kv("supported_abis", Build.SUPPORTED_ABIS.joinToString(" "))
        kv("android_release", Build.VERSION.RELEASE)
        kv("sdk_int", Build.VERSION.SDK_INT)
        kv("fingerprint", Build.FINGERPRINT)
        kv("probably_emulator", isProbablyEmulator())
        kv("available_processors", cores)
        for (c in 0 until cores) {
            kv("cpu${c}_max_freq_khz", readSys("/sys/devices/system/cpu/cpu$c/cpufreq/cpuinfo_max_freq"))
        }
        kv("jvm_max_memory_mib", Runtime.getRuntime().maxMemory() / (1024 * 1024))
        kv("vm_version", System.getProperty("java.vm.version"))
        kv("app_version", pInfo.versionName)
        kv("app_debuggable", isDebuggable(context))
        kv("debugger_connected", Debug.isDebuggerConnected())
        kv("kotlin_version", KotlinVersion.CURRENT)
        kv("coroutines_version", COROUTINES_VERSION)
        kv("build_type", if (isDebuggable(context)) "debug" else "release")
        for ((k, v) in extra) kv(k, v)
        return sb.toString()
    }
}
