package com.smartledger.prototype

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.Charset
import java.security.MessageDigest
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

internal const val MAX_IMPORT_BYTES = 5 * 1024 * 1024
internal const val MAX_IMPORT_ROWS = 5000

internal enum class LedgerImportFormat(val key: String, val label: String) {
    SMARTLEDGER("smartledger", "Yuukachan 导出"), WECHAT("wechat", "微信 CSV"),
    ALIPAY("alipay", "支付宝 CSV"), TEMPLATE("template", "通用 CSV")
}

internal data class LedgerImportRow(
    val line: Int, val id: String, val format: LedgerImportFormat,
    val amountMinor: Long, val type: String, val paidAtMillis: Long,
    val localDate: LocalDate, val dateOnly: Boolean,
    val category: String, val merchant: String, val channel: String, val note: String,
    val externalId: Boolean, val eventKind: String, val originalAccount: String,
)

internal data class LedgerImportIssue(val line: Int, val reason: String)
internal data class LedgerImportPreview(
    val format: LedgerImportFormat, val encoding: String, val rows: List<LedgerImportRow>,
    val issues: List<LedgerImportIssue>, val ignoredSummaries: Int, val exactDuplicates: Int,
)
internal class LedgerImportException(message: String) : IllegalArgumentException(message)

/** Strict decoding prevents an unreadable file from becoming an apparently valid set of bills. */
internal fun decodeLedgerImport(bytes: ByteArray): Pair<String, String> {
    if (bytes.isEmpty()) throw LedgerImportException("文件为空。")
    if (bytes.size > MAX_IMPORT_BYTES) throw LedgerImportException("CSV 文件不能超过 5 MB。")
    if (bytes.take(4).any { it == 0.toByte() }) throw LedgerImportException("不支持此编码或二进制文件，请选择 UTF-8 或 GB18030 CSV。")
    for (name in listOf("UTF-8", "GB18030")) {
        try {
            val text = Charset.forName(name).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            if ('\u0000' in text) throw LedgerImportException("CSV 含有无效字符。")
            return text.removePrefix("\uFEFF") to name
        } catch (_: java.nio.charset.CharacterCodingException) { /* Try the supported legacy encoding. */ }
    }
    throw LedgerImportException("无法读取文件编码，请导出为 UTF-8 或 GB18030 CSV。")
}

internal fun parseLedgerImport(bytes: ByteArray, zone: ZoneId = ZoneId.systemDefault()): LedgerImportPreview {
    val (text, encoding) = decodeLedgerImport(bytes)
    return parseLedgerImportText(text, encoding, zone)
}

private data class CsvRecord(val line: Int, val fields: List<String>)
private data class ImportDate(val millis: Long, val date: LocalDate, val key: String, val dateOnly: Boolean)

internal fun parseLedgerImportText(text: String, encoding: String = "UTF-8", zone: ZoneId = ZoneId.systemDefault()): LedgerImportPreview {
    if (text.length > MAX_IMPORT_BYTES) throw LedgerImportException("CSV 内容过大。")
    val records = csvRecords(text.removePrefix("\uFEFF"))
    val headerIndex = records.take(80).indexOfFirst { record ->
        val names = record.fields.map(::headerName)
        names.any { it in dateHeaders } && names.any { it in amountHeaders } && names.any { it in directionHeaders }
    }
    if (headerIndex < 0) throw LedgerImportException("未找到支持的 CSV 表头。需要日期、收支方向与金额列。支持 Yuukachan、微信、支付宝或通用模板。")
    val header = records[headerIndex].fields.map(::headerName)
    if (header.filter(String::isNotEmpty).groupingBy { it }.eachCount().any { it.value > 1 }) {
        throw LedgerImportException("CSV 表头存在同名列，无法安全确定字段。")
    }
    if (header.count { it in amountHeaders } != 1 || header.count { it in directionHeaders } != 1) {
        throw LedgerImportException("CSV 存在多列金额或收支方向，无法安全确定字段。")
    }
    val format = when {
        "记录类型" in header -> LedgerImportFormat.SMARTLEDGER
        "交易单号" in header && "当前状态" in header -> LedgerImportFormat.WECHAT
        "交易状态" in header && ("交易订单号" in header || "交易号" in header) -> LedgerImportFormat.ALIPAY
        else -> LedgerImportFormat.TEMPLATE
    }
    val dataRecords = records.drop(headerIndex + 1).filterNot { it.fields.all(String::isBlank) }
    if (dataRecords.size > MAX_IMPORT_ROWS) throw LedgerImportException("单次最多导入 5000 行，请拆分文件。")
    val rows = mutableListOf<LedgerImportRow>()
    val issues = mutableListOf<LedgerImportIssue>()
    val seen = mutableMapOf<String, LedgerImportRow?>()
    var summaries = 0
    var duplicates = 0
    for (record in dataRecords) {
        if (record.fields.firstOrNull()?.trim()?.startsWith("---") == true) continue
        if (record.fields.size != header.size && !(record.fields.size == header.size + 1 && record.fields.last().isBlank())) {
            issues += LedgerImportIssue(record.line, "列数与表头不一致。")
            continue
        }
        fun field(vararg aliases: String): String = aliases.firstNotNullOfOrNull { name ->
            header.indexOf(name).takeIf { it >= 0 }?.let { record.fields.getOrNull(it)?.trim() }
        }.orEmpty()
        fun nonblankField(vararg aliases: String): String = aliases.asSequence()
            .map { field(it) }.firstOrNull(String::isNotBlank).orEmpty()
        try {
            val recordType = field("记录类型")
            if (format == LedgerImportFormat.SMARTLEDGER && recordType in setOf("期间合计", "分类汇总")) { summaries++; continue }
            if (recordType == "退款明细") throw LedgerImportException("退款明细需要关联原账单，请在原单登记退款；此行不导入。")
            if (format == LedgerImportFormat.SMARTLEDGER && recordType != "账单明细") throw LedgerImportException("不是可导入的账单明细。")
            val status = field("当前状态", "交易状态")
            val transactionType = field("交易类型", "类型")
            val declaredCategory = field("分类", "交易分类").takeUnless { it in setOf("/", "--") }.orEmpty()
            val refund = field("成功退款(元)", "退款金额")
            if ("退款" in status || "退还" in status || "退款" in transactionType || "退还" in transactionType ||
                declaredCategory in refundCategories || recordType in refundCategories ||
                (refund.isNotBlank() && refund !in setOf("0", "0.00", "0.0", "/", "--"))) {
                throw LedgerImportException("此行含退款信息，需在原账单登记退款，不自动重建退款关系。")
            }
            if (internalTransferMarkers.any { it in transactionType || it in declaredCategory || it in recordType }) {
                throw LedgerImportException("内部转账或资金划转需要双账户关联，不作为普通收支导入。")
            }
            if (format == LedgerImportFormat.WECHAT || format == LedgerImportFormat.ALIPAY || header.any { it in setOf("当前状态", "交易状态") }) {
                if (status !in successfulImportStatuses) throw LedgerImportException("交易未明确成功，不导入。")
            }
            if (nonSpendingTypes.any { it in transactionType }) throw LedgerImportException("充值、提现、还款或理财记录不作为普通收支导入。")
            val direction = field("收支方向", "收/支", "收支", "方向")
            val type = when (direction.uppercase(Locale.ROOT)) {
                "支出", "EXPENSE" -> "EXPENSE"
                "收入", "INCOME" -> "INCOME"
                else -> throw LedgerImportException("仅导入明确的收入或支出；中性记录、内部转账或未明确方向的记录不导入。")
            }
            val currency = field("币种", "货币")
            if (currency.isNotBlank() && currency.uppercase(Locale.ROOT) !in setOf("CNY", "RMB", "人民币", "元")) throw LedgerImportException("目前仅支持人民币账单。")
            val amount = parseImportAmount(field("金额(元)", "金额", "金额（元）"))
                ?: throw LedgerImportException("金额应大于 0，最多两位小数，不接受负数或不明确金额。")
            val date = parseImportDate(nonblankField("交易时间", "日期", "付款时间", "交易创建时间", "时间"), zone)
                ?: throw LedgerImportException("日期无效，支持 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss。")
            val category = declaredCategory
            val merchant = field("商户或来源", "交易对方", "商户", "来源")
            val rawNote = field("备注")
            val description = field("商品说明", "商品", "商品名称")
            val note = if (rawNote.isBlank() || rawNote in setOf("/", "--")) description.takeUnless { it in setOf("/", "--") }.orEmpty() else rawNote
            val channel = field("渠道").ifBlank { when (format) { LedgerImportFormat.WECHAT -> "微信支付"; LedgerImportFormat.ALIPAY -> "支付宝"; else -> "CSV导入" } }
            val account = field("账户", "支付方式", "收/付款方式")
            if (category.length > 40 || merchant.length > 60 || note.length > 200 || channel.length > 40 || account.length > 80) throw LedgerImportException("分类、商户、备注或账户文字过长，请检查此行。")
            if (listOf(category, merchant, note, channel).any { value -> value.any { it == '\u0000' || (it.isISOControl() && it !in listOf('\r', '\n', '\t')) } }) throw LedgerImportException("文字含无效控制字符。")
            val external = field("交易单号", "交易订单号", "交易号").takeUnless { it.isBlank() || it in setOf("/", "--") }
            if (external != null && !external.matches(Regex("[A-Za-z0-9_-]{4,128}"))) throw LedgerImportException("交易单号格式无效。")
            val eventKind = when { "转账" in transactionType -> "TRANSFER"; "红包" in transactionType -> "RED_PACKET"; else -> "PAYMENT" }
            val id = ledgerImportIdentity(format, external, listOf(date.key, type, amount.toString(), category, merchant, channel, note, account, eventKind))
            val accepted = LedgerImportRow(record.line, id, format, amount, type, date.millis, date.date, date.dateOnly,
                category, merchant, channel, note, external != null, eventKind, account)
            if (seen.containsKey(id)) {
                val previous = seen[id]
                if (previous != null && previous.copy(line = accepted.line) == accepted) {
                    duplicates++
                    issues += LedgerImportIssue(record.line, "与本文件其他行完全重复，已跳过。无交易号的同内容记录无法区分。")
                } else {
                    if (previous != null) {
                        rows.remove(previous)
                        issues += LedgerImportIssue(previous.line, "同一交易标识存在内容冲突，相关行均不导入。")
                    }
                    seen[id] = null
                    issues += LedgerImportIssue(record.line, "同一交易标识存在内容冲突，相关行均不导入。")
                }
                continue
            }
            seen[id] = accepted
            rows += accepted
        } catch (invalid: LedgerImportException) {
            issues += LedgerImportIssue(record.line, invalid.message ?: "记录无效。")
        }
    }
    return LedgerImportPreview(format, encoding, rows, issues, summaries, duplicates)
}

internal fun ledgerImportIdentity(format: LedgerImportFormat, externalId: String?, fields: List<String>): String {
    val contents = externalId ?: fields.joinToString("") { "${it.length}:$it" }
    val hash = MessageDigest.getInstance("SHA-256").digest(contents.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    return "import:${format.key}:${if (externalId != null) "id" else "row"}:$hash"
}

/** Different trusted same-provider transaction IDs must not collapse merely for equal amounts. */
internal fun isDistinctImportedTransaction(row: LedgerImportRow, existingId: String, existingSource: String): Boolean =
    row.externalId && existingSource == "IMPORTED" && existingId != row.id && existingId.startsWith("import:${row.format.key}:id:")

internal fun allImportedMatchesDistinct(row: LedgerImportRow, matches: List<Pair<String, String>>): Boolean =
    matches.isNotEmpty() && matches.all { (id, source) -> isDistinctImportedTransaction(row, id, source) }

private val dateHeaders = setOf("交易时间", "日期", "付款时间", "交易创建时间", "时间")
private val amountHeaders = setOf("金额", "金额(元)")
private val directionHeaders = setOf("收支方向", "收/支", "收支", "方向")
private val successfulImportStatuses = setOf("支付成功", "交易成功", "收款成功", "已收款", "已收钱", "对方已收钱", "已到账", "成功")
private val nonSpendingTypes = listOf("充值", "提现", "还款", "理财", "基金", "零钱通", "余额宝")
private val internalTransferMarkers = listOf("内部转账", "账户互转", "资金划转")
private val refundCategories = setOf("退款", "退款收入", "退款支出", "退货退款", "收到退款", "退还款项")
private fun headerName(value: String) = Normalizer.normalize(value.removePrefix("\uFEFF").trim(), Normalizer.Form.NFKC).replace(" ", "")

private fun parseImportAmount(raw: String): Long? {
    val value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC).removePrefix("¥").removeSuffix("元").trim()
    if (!value.matches(Regex("(?:0|[1-9][0-9]{0,7}|[1-9][0-9]{0,2}(?:,[0-9]{3}){1,2})(?:\\.[0-9]{1,2})?"))) return null
    val plain = value.replace(",", "")
    if (plain.substringBefore('.').length > 8) return null
    val minor = plain.substringBefore('.').toLong() * 100 + plain.substringAfter('.', "").padEnd(2, '0').toLong()
    return minor.takeIf { it > 0 }
}

private fun parseImportDate(raw: String, zone: ZoneId): ImportDate? {
    val clean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC).replace('/', '-').replace('T', ' ')
    for (pattern in listOf("uuuu-MM-dd HH:mm:ss", "uuuu-MM-dd HH:mm", "uuuu-M-d H:m:s", "uuuu-MM-dd")) {
        try {
            val formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
            val dayOnly = pattern == "uuuu-MM-dd"
            val local = if (dayOnly) LocalDate.parse(clean, formatter).atStartOfDay() else LocalDateTime.parse(clean, formatter)
            val millis = local.atZone(zone).toInstant().toEpochMilli()
            if (millis <= 0 || local.year !in 1970..2099) return null
            return ImportDate(millis, local.toLocalDate(), local.toString(), dayOnly)
        } catch (_: java.time.DateTimeException) { /* Try another supported format. */ }
    }
    return null
}

/** RFC4180-style quoted commas/newlines/doubled quotes; malformed syntax aborts the whole preview. */
private fun csvRecords(text: String): List<CsvRecord> {
    val records = mutableListOf<CsvRecord>()
    val row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var closed = false
    var line = 1
    var rowLine = 1
    var index = 0
    fun finishCell() { row.add(cell.toString()); cell.setLength(0); closed = false; if (row.size > 80) throw LedgerImportException("CSV 列数过多。") }
    fun finishRow() { finishCell(); records += CsvRecord(rowLine, row.toList()); row.clear(); if (records.size > MAX_IMPORT_ROWS + 80) throw LedgerImportException("CSV 行数过多，最多 5000 行账单。") }
    while (index < text.length) {
        val char = text[index]
        if (quoted) {
            if (char == '"') {
                if (text.getOrNull(index + 1) == '"') { cell.append('"'); index++ } else { quoted = false; closed = true }
            } else { cell.append(char); if (char == '\n' || (char == '\r' && text.getOrNull(index + 1) != '\n')) line++ }
        } else when (char) {
            '"' -> { if (cell.isNotEmpty() || closed) throw LedgerImportException("第 $line 行引号格式无效。"); quoted = true }
            ',' -> finishCell()
            '\r', '\n' -> { finishRow(); if (char == '\r' && text.getOrNull(index + 1) == '\n') index++; line++; rowLine = line }
            else -> { if (closed) { if (!char.isWhitespace()) throw LedgerImportException("第 $line 行引号后的内容无效。") } else cell.append(char) }
        }
        if (cell.length > 20_000 || row.size > 80) throw LedgerImportException("CSV 单元格或列数过多。")
        index++
    }
    if (quoted) throw LedgerImportException("CSV 引号未闭合，未读取任何账单。")
    if (cell.isNotEmpty() || row.isNotEmpty() || closed) finishRow()
    return records
}
