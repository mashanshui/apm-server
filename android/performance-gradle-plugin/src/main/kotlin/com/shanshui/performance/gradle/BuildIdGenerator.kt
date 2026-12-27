package com.shanshui.performance.gradle

import org.w3c.dom.Element
import java.io.File
import java.time.Clock
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** 构建标识生成、协议校验与 AndroidManifest `<meta-data>` 安全注入工具。 */
internal object BuildIdGenerator {

    /** AndroidManifest meta-data 键名，与 `performance-core` 的 `ApplicationMetadataResolver` 保持一致。 */
    const val MANIFEST_META_DATA_NAME: String = "com.shanshui.performance.BUILD_ID"

    /** Android XML 命名空间。 */
    private const val ANDROID_NS_URI: String = "http://schemas.android.com/apk/res/android"

    /** 协议允许的最大 buildId 长度。 */
    const val MAX_BUILD_ID_LENGTH: Int = 256

    /** UTC 毫秒时间戳格式。 */
    private val TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS")

    /**
     * 生成一次构建专用的稳定 buildId，格式为 `<versionName>-<versionCode>-<utcMillis>-<random8>`。
     * 若总长度超出 256 字符边界，会安全裁剪版本前缀并保留时间戳与随机后缀确保唯一性。
     *
     * @param versionName 当前变体版本名。
     * @param versionCode 当前变体版本号。
     * @param clock 时间源，便于测试注入。
     * @param randomSuffix 随机后缀，默认取 UUID 前 8 位。
     * @return 合法的非空构建标识。
     */
    fun generate(
        versionName: String,
        versionCode: Int,
        clock: Clock = Clock.systemUTC(),
        randomSuffix: String = UUID.randomUUID().toString().replace("-", "").take(8),
    ): String {
        val safeVersion = sanitizeSegment(versionName).ifEmpty { "unknown" }
        val timestamp = ZonedDateTime.now(clock).withZoneSameInstant(ZoneOffset.UTC)
            .format(TIMESTAMP_FORMATTER)
        val suffix = "-$versionCode-$timestamp-$randomSuffix"
        val maxPrefixLength = (MAX_BUILD_ID_LENGTH - suffix.length).coerceAtLeast(1)
        val prefix = if (safeVersion.length > maxPrefixLength) {
            safeVersion.take(maxPrefixLength).trimEnd()
        } else {
            safeVersion
        }
        return validate("$prefix$suffix")
    }

    /**
     * 校验构建标识是否满足服务端协议约束：非空、长度 1..256、无首尾空白字符且不含控制字符。
     *
     * @param value 待校验的构建标识。
     * @return 校验通过的原值。
     */
    fun validate(value: String): String {
        require(value.isNotEmpty() && value.length <= MAX_BUILD_ID_LENGTH) {
            "buildId 长度必须在 1..$MAX_BUILD_ID_LENGTH 之间"
        }
        val first = value.codePointAt(0)
        val last = value.codePointBefore(value.length)
        require(!isBlankCodePoint(first) && !isBlankCodePoint(last)) {
            "buildId 不允许包含首尾空白字符"
        }
        var idx = 0
        while (idx < value.length) {
            val cp = value.codePointAt(idx)
            require(!Character.isISOControl(cp)) { "buildId 不允许包含控制字符" }
            idx += Character.charCount(cp)
        }
        return value
    }

    /**
     * 将 `<meta-data android:name="com.shanshui.performance.BUILD_ID" android:value="..." />`
     * 写入合并后的 `AndroidManifest.xml` 文件；若已存在同名节点则原地更新其 `android:value`。
     *
     * @param inputManifest 原始合并后的 AndroidManifest.xml。
     * @param outputManifest 注入完成后的输出文件。
     * @param buildId 已校验的构建标识。
     */
    fun injectIntoManifest(inputManifest: File, outputManifest: File, buildId: String) {
        val validatedBuildId = validate(buildId)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val document = factory.newDocumentBuilder().parse(inputManifest)
        val manifestElement = document.documentElement
            ?: error("AndroidManifest.xml 缺少根节点: ${inputManifest.name}")
        if (manifestElement.getAttributeNS("http://www.w3.org/2000/xmlns/", "android").isNullOrEmpty() &&
            manifestElement.getAttribute("xmlns:android").isNullOrEmpty()
        ) {
            manifestElement.setAttribute("xmlns:android", ANDROID_NS_URI)
        }

        val applications = manifestElement.getElementsByTagName("application")
        require(applications.length > 0) {
            "AndroidManifest.xml 缺少 <application> 节点，无法注入 BUILD_ID"
        }
        val applicationElement = applications.item(0) as Element

        // 查找已有的同名 meta-data，避免重复写入导致清单合并冲突。
        var existingMetaData: Element? = null
        val children = applicationElement.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.localName == "meta-data") {
                val nameAttr = node.getAttributeNS(ANDROID_NS_URI, "name")
                    .ifEmpty { node.getAttribute("android:name") }
                if (nameAttr == MANIFEST_META_DATA_NAME) {
                    existingMetaData = node
                    break
                }
            }
        }

        val targetElement = existingMetaData ?: document.createElement("meta-data").also {
            it.setAttributeNS(ANDROID_NS_URI, "android:name", MANIFEST_META_DATA_NAME)
            applicationElement.appendChild(it)
        }
        // AAPT2 会将纯数字、布尔值等字面量编译为非字符串。转义首字符可强制保留原值。
        val manifestValue = if (validatedBuildId.matches(Regex("[a-zA-Z0-9._]+-[a-zA-Z0-9._-]+")) &&
            validatedBuildId.toDoubleOrNull() == null) {
            validatedBuildId
        } else {
            "\\u" + validatedBuildId.first().code.toString(16).padStart(4, '0') +
                validatedBuildId.drop(1).replace("\\", "\\\\")
        }
        targetElement.removeAttributeNS(ANDROID_NS_URI, "resource")
        targetElement.setAttributeNS(ANDROID_NS_URI, "android:value", manifestValue)

        outputManifest.parentFile?.mkdirs()
        val transformer = TransformerFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        }.newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "yes")
        }
        transformer.transform(DOMSource(document), StreamResult(outputManifest))
    }

    /** 清理自动生成前缀中的空白与控制字符，确保生成的 buildId 始终符合服务端要求。 */
    private fun sanitizeSegment(raw: String): String {
        val sb = StringBuilder(raw.length)
        var idx = 0
        while (idx < raw.length) {
            val cp = raw.codePointAt(idx)
            if (!Character.isISOControl(cp) && !isBlankCodePoint(cp)) {
                sb.appendCodePoint(cp)
            }
            idx += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** 判断码点是否为空白或空格分隔符。 */
    private fun isBlankCodePoint(codePoint: Int): Boolean {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
    }
}
