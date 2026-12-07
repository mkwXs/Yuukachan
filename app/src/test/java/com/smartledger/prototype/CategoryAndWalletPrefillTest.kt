package com.smartledger.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategoryAndWalletPrefillTest {
    @Test
    fun everyBuiltInCategoryBelongsToOneGroup() {
        val categories = defaultLedgerCategories()
        val groups = groupLedgerCategories(categories)
        assertEquals(14, groups.size)
        assertEquals(categories.map { it.id }.sorted(), groups.flatMap { it.categories }.map { it.id }.sorted())
        assertEquals(listOf("咖啡茶饮"), groupLedgerCategories(categories, "咖啡").single().categories.map { it.name })
        assertEquals("餐饮生鲜", groupLedgerCategories(categories, "餐饮生鲜").single().group.name)
        val custom = LedgerCategory("custom", "EXPENSE", "露营装备", "travel", 500)
        assertEquals("费用其他", groupLedgerCategories(listOf(custom)).single().group.name)
    }

    @Test
    fun channelSuggestionUsesAnExistingUniqueAccountAndExplicitMethodTakesPriority() {
        val weChat = WalletAccount("wechat", "微信支付", "E_WALLET", 0)
        val bank = WalletAccount("bank", "招商银行卡（1234）", "BANK", 0)
        val alipay = WalletAccount("alipay", "支付宝", "E_WALLET", 0)
        val accounts = listOf(weChat, bank, alipay)
        val payment = PaymentCandidate(500, "", "微信支付", 1L, "fixture", direction = "EXPENSE")

        assertEquals("wechat", defaultWalletAccountId(payment, accounts))
        assertEquals("alipay", defaultWalletAccountId(payment.copy(channel = "支付宝"), accounts))
        assertEquals("bank", defaultWalletAccountId(payment.copy(fundingHint = "CARD:1234"), accounts))
        assertNull(defaultWalletAccountId(payment.copy(fundingHint = "CARD:0000"), accounts))
        assertNull(defaultWalletAccountId(payment.copy(fundingHint = UNKNOWN_FUNDING_METHOD), accounts))
        assertNull(defaultWalletAccountId(payment.copy(reviewRequired = true), accounts))
        assertNull(defaultWalletAccountId(payment, accounts + weChat.copy(id = "second", name = "微信零钱")))
    }
}
