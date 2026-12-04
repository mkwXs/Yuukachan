package com.smartledger.prototype

import java.time.LocalDate
import java.time.ZoneId

private val zone = ZoneId.of("Asia/Hong_Kong")
private const val templateHeader = "日期,收支方向,金额,分类,商户,渠道,备注"
private const val templateRow = "2026-12-04 12:00:00,支出,36.80,餐饮,食堂,现金,午餐"
private const val wxHeader = "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注"
private const val wxRow = "2026-12-04 12:00:00,商户消费,食堂,午餐,支出,36.80,零钱,支付成功,WX000000001,SHOP000001,/"
private fun csv(vararg lines: String) = lines.joinToString("\r\n")
private fun parse(value: String) = parseLedgerImportText(value, zone = zone)
private fun invalid(block: () -> Unit): Boolean = try { block(); false } catch (_: LedgerImportException) { true }

fun main() {
    val checks = listOf<Pair<String, () -> Boolean>>(
        "generic expense uses exact minor units and direction" to {
            val row = parse(csv(templateHeader, templateRow)).rows.single()
            row.amountMinor == 3680L && row.type == "EXPENSE" && row.merchant == "食堂" && row.note == "午餐"
        },
        "income is preserved" to { parse(csv(templateHeader, templateRow.replace("支出", "收入"))).rows.single().type == "INCOME" },
        "strict valid local date determines timestamp" to {
            val row = parse(csv(templateHeader, templateRow)).rows.single()
            row.localDate == LocalDate.of(2026, 12, 4) && row.paidAtMillis == LocalDate.of(2026,12,4).atTime(12,0).atZone(zone).toInstant().toEpochMilli()
        },
        "date-only export uses midnight explicitly" to {
            val row = parse(csv(templateHeader, templateRow.replace(" 12:00:00", ""))).rows.single()
            row.dateOnly && row.paidAtMillis == row.localDate.atStartOfDay(zone).toInstant().toEpochMilli()
        },
        "slash datetime is supported" to { parse(csv(templateHeader, templateRow.replace("2026-12-04", "2026/12/04"))).rows.size == 1 },
        "invalid calendar dates do not normalize" to { parse(csv(templateHeader, templateRow.replace("2026-12-04", "2026-02-30"))).rows.isEmpty() },
        "zero amount rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "0.00"))).rows.isEmpty() },
        "negative amount rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "-36.80"))).rows.isEmpty() },
        "sub-cent precision rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "36.801"))).rows.isEmpty() },
        "scientific notation rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "3.68e1"))).rows.isEmpty() },
        "eight yuan digits bounded" to { parse(csv(templateHeader, templateRow.replace("36.80", "99999999.99"))).rows.single().amountMinor == 9999999999L },
        "oversized amount rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "100000000"))).rows.isEmpty() },
        "quoted thousand separators accepted" to { parse(csv(templateHeader, templateRow.replace("36.80", "\"1,236.80\""))).rows.single().amountMinor == 123680L },
        "broken thousand grouping rejected" to { parse(csv(templateHeader, templateRow.replace("36.80", "\"12,36.80\""))).rows.isEmpty() },
        "quoted commas retained as text" to { parse(csv(templateHeader, templateRow.replace("食堂", "\"食堂,二楼\""))).rows.single().merchant == "食堂,二楼" },
        "quoted newline retained" to { parse(csv(templateHeader, templateRow.replace("午餐", "\"午餐\n补记\""))).rows.single().note == "午餐\n补记" },
        "doubled quotes decoded" to { parse(csv(templateHeader, templateRow.replace("食堂", "\"食堂\"\"一号\""))).rows.single().merchant == "食堂\"一号" },
        "unclosed quote aborts file preview" to { invalid { parse(csv(templateHeader, templateRow + ",\"unterminated")) } },
        "unquoted embedded quote aborts file preview" to { invalid { parse(csv(templateHeader, templateRow.replace("食堂", "食\"堂"))) } },
        "wrong column count flagged not silently shifted" to { parse(csv(templateHeader, templateRow + ",extra")).let { it.rows.isEmpty() && it.issues.size == 1 } },
        "duplicate header rejected" to { invalid { parse(csv(templateHeader + ",金额", templateRow + ",10")) } },
        "ambiguous money aliases rejected" to { invalid { parse(csv(templateHeader + ",金额(元)", templateRow + ",10")) } },
        "missing required headers rejected" to { invalid { parse("商户,备注\n食堂,午餐") } },
        "foreign currency rejected" to { parse(csv(templateHeader + ",币种", templateRow + ",USD")).rows.isEmpty() },
        "UTF8 BOM supported" to { parseLedgerImport(("\uFEFF" + csv(templateHeader, templateRow)).toByteArray(), zone).encoding == "UTF-8" },
        "legacy GB18030 supported without mojibake" to {
            val result = parseLedgerImport(csv(templateHeader, templateRow).toByteArray(charset("GB18030")), zone)
            result.encoding == "GB18030" && result.rows.single().merchant == "食堂"
        },
        "empty file rejected" to { invalid { parseLedgerImport(byteArrayOf(), zone) } },
        "file byte budget enforced" to { invalid { parseLedgerImport(ByteArray(MAX_IMPORT_BYTES + 1), zone) } },
        "row budget enforced before dedupe" to { invalid { parse(templateHeader + "\n" + List(MAX_IMPORT_ROWS + 1) { templateRow }.joinToString("\n")) } },
        "WeChat CSV recognized and transaction ID used" to {
            val result = parse(csv(wxHeader, wxRow)); val row = result.rows.single()
            result.format == LedgerImportFormat.WECHAT && row.externalId && row.channel == "微信支付" && row.id.startsWith("import:wechat:id:")
        },
        "provider metadata before header is ignored" to { parse(csv("微信支付账单明细", "起始时间：2026-12-01", wxHeader, wxRow)).rows.size == 1 },
        "unsuccessful provider rows not imported" to { parse(csv(wxHeader, wxRow.replace("支付成功", "待支付"))).rows.isEmpty() },
        "generic CSV supplied failed status cannot bypass status validation" to {
            parse(csv(templateHeader + ",交易状态", templateRow + ",交易失败")).rows.isEmpty()
        },
        "generic CSV supplied empty status not treated as success" to {
            parse(csv(templateHeader + ",交易状态", templateRow + ",")).rows.isEmpty()
        },
        "generic CSV explicit recharge type cannot bypass provider check" to {
            parse(csv(templateHeader + ",交易类型", templateRow + ",零钱充值")).rows.isEmpty()
        },
        "generic explicit internal transfer not an expense" to {
            parse(csv(templateHeader + ",交易类型", templateRow + ",内部转账")).rows.isEmpty()
        },
        "generic internal-account transfer category also excluded" to {
            parse(csv(templateHeader, templateRow.replace("餐饮", "账户互转"))).rows.isEmpty()
        },
        "plain external transfer keeps income rather than internal transfer" to {
            val row = parse(csv(templateHeader + ",交易类型", templateRow.replace("支出", "收入") + ",转账")).rows.single()
            row.type == "INCOME" && row.eventKind == "TRANSFER"
        },
        "neutral transfers not treated as income" to { parse(csv(wxHeader, wxRow.replace(",支出,", ",不计收支,"))).rows.isEmpty() },
        "wallet recharge not ordinary expense" to { parse(csv(wxHeader, wxRow.replace("商户消费", "零钱充值"))).rows.isEmpty() },
        "refund status requires original link" to { parse(csv(wxHeader, wxRow.replace("支付成功", "已全额退款"))).rows.isEmpty() },
        "received transfer preserves transaction kind and income" to {
            val row = parse(csv(wxHeader, wxRow.replace("商户消费", "转账").replace(",支出,", ",收入,").replace("支付成功", "已收钱"))).rows.single()
            row.type == "INCOME" && row.eventKind == "TRANSFER"
        },
        "same provider transaction reparsed stays stable independent of file alias" to {
            parse(csv(wxHeader, wxRow)).rows.single().id == parse(csv("微信支付账单明细", wxHeader, wxRow)).rows.single().id
        },
        "different trustworthy transaction IDs remain distinct with equal time amount" to {
            val rows = parse(csv(wxHeader, wxRow, wxRow.replace("WX000000001", "WX000000002"))).rows
            rows.size == 2 && rows[0].id != rows[1].id && isDistinctImportedTransaction(rows[1], rows[0].id, "IMPORTED")
        },
        "exact duplicate ID row in file skipped" to {
            val preview = parse(csv(wxHeader, wxRow, wxRow)); preview.rows.size == 1 && preview.exactDuplicates == 1
        },
        "conflicting same ID rows all rejected rather than first winning" to {
            val preview = parse(csv(wxHeader, wxRow, wxRow.replace("36.80", "45.00")))
            preview.rows.isEmpty() && preview.issues.size == 2
        },
        "no-ID identical rows conservatively skip" to { parse(csv(templateHeader, templateRow, templateRow)).let { it.rows.size == 1 && it.exactDuplicates == 1 } },
        "manual possible duplicate cannot be acknowledged as a distinct transaction" to {
            val row = parse(csv(wxHeader, wxRow)).rows.single(); !allImportedMatchesDistinct(row, listOf("manual-id" to "MANUAL"))
        },
        "mixed imported and manual matches cannot bypass duplicate guard" to {
            val rows = parse(csv(wxHeader, wxRow, wxRow.replace("WX000000001", "WX000000002"))).rows
            !allImportedMatchesDistinct(rows[1], listOf(rows[0].id to "IMPORTED", "manual-id" to "MANUAL"))
        },
        "different provider IDs cannot bypass duplicate guard" to {
            val row = parse(csv(wxHeader, wxRow)).rows.single(); !allImportedMatchesDistinct(row, listOf("import:alipay:id:abc" to "IMPORTED"))
        },
        "no-ID existing import cannot bypass duplicate guard" to {
            val row = parse(csv(wxHeader, wxRow)).rows.single(); !allImportedMatchesDistinct(row, listOf("import:wechat:row:abc" to "IMPORTED"))
        },
        "SmartLedger summaries excluded and refund links explicitly skipped" to {
            val header = "记录类型,统计期间,日期,收支方向,分类,金额（元）,商户或来源,账户,渠道,备注"
            val result = parse(csv(header, "期间合计,2026-12,,支出,合计,36.80,,,,", "分类汇总,2026-12,,支出,餐饮,36.80,,,,",
                "账单明细,2026-12,2026-12-04,支出,餐饮,36.80,食堂,,现金,午餐", "退款明细,2026-12,2026-12-04,收入,餐饮,10.00,食堂,,现金,退款"))
            result.rows.size == 1 && result.ignoredSummaries == 2 && result.issues.single().reason.contains("退款")
        },
        "Alipay common header and GB style directions supported" to {
            val header = "交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注"
            val result = parse(csv(header, "2026-12-04 12:00:00,餐饮美食,食堂,user,午餐,支出,36.80,余额,交易成功,ALI000000001,SHOP1,/"))
            result.format == LedgerImportFormat.ALIPAY && result.rows.single().channel == "支付宝"
        },
        "Alipay explicit refund category cannot become ordinary income" to {
            val header = "交易时间,交易分类,交易对方,收/支,金额,交易状态,交易订单号"
            parse(csv(header, "2026-12-04 12:00:00,退款收入,食堂,收入,36.80,交易成功,ALI000000001")).rows.isEmpty()
        },
        "blank payment date falls back to valid creation date for completed income" to {
            val header = "付款时间,交易创建时间,交易分类,交易对方,收/支,金额,交易状态,交易号"
            parse(csv(header, ",2026-12-04 12:00:00,其他,付款方,收入,36.80,交易成功,ALI000000001")).rows.single().type == "INCOME"
        },
        "overlong notes flagged rather than silently truncated" to { parse(csv(templateHeader, templateRow.replace("午餐", "长".repeat(201)))).rows.isEmpty() },
        "formula-like cell remains literal text" to { parse(csv(templateHeader, templateRow.replace("食堂", "=1+1"))).rows.single().merchant == "=1+1" },
    )
    var failed = 0
    checks.forEach { (name, check) ->
        try { if (!check()) { failed++; println("FAIL: $name") } }
        catch (error: Throwable) { failed++; println("FAIL: $name (${error.javaClass.simpleName}: ${error.message})") }
    }
    println("Ledger CSV import: ${checks.size - failed}/${checks.size} passed")
    check(failed == 0)
}
