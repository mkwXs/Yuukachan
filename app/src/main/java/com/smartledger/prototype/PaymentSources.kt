package com.smartledger.prototype

internal object PaymentSources {
    const val WECHAT = "com.tencent.mm"
    const val ALIPAY = "com.eg.android.AlipayGphone"
    const val MEITUAN = "com.sankuai.meituan"
    private const val DOUYIN = "com.ss.android.ugc.aweme"

    private val channels = mapOf(
        WECHAT to "微信支付",
        ALIPAY to "支付宝",
        MEITUAN to "美团",
        DOUYIN to "抖音",
    )

    val packages: Set<String> get() = channels.keys
    val checkoutPackages = setOf(MEITUAN, DOUYIN, ALIPAY, WECHAT)

    fun channel(packageName: String): String? = channels[packageName]
}
