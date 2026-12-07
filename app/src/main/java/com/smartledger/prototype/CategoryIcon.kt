package com.smartledger.prototype

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

internal enum class CategoryIcon(val id: String, val label: String, @DrawableRes val drawable: Int) {
    FOOD("food", "餐饮", R.drawable.ic_category_food),
    TRANSIT("transit", "交通", R.drawable.ic_category_transit),
    SHOPPING("shopping", "购物", R.drawable.ic_category_shopping),
    HOME("home", "居家", R.drawable.ic_category_home),
    OTHER("other", "其他", R.drawable.ic_category_other),
    SALARY("salary", "工资", R.drawable.ic_category_salary),
    BONUS("bonus", "奖励", R.drawable.ic_category_bonus),
    BUSINESS("business", "工作", R.drawable.ic_category_business),
    HEART("heart", "爱心", R.drawable.ic_category_heart),
    STUDY("study", "学习", R.drawable.ic_category_study),
    ENTERTAINMENT("entertainment", "娱乐", R.drawable.ic_category_entertainment),
    HEALTH("health", "健康", R.drawable.ic_category_health),
    TRAVEL("travel", "旅行", R.drawable.ic_category_travel),
    TRANSFER("transfer", "转账", R.drawable.ic_category_transfer),
    GIFT("gift", "礼物", R.drawable.ic_category_gift),
    BILL("bill", "账单", R.drawable.ic_category_bill),

    BREAKFAST("breakfast", "早餐", R.drawable.ic_category_breakfast),
    DELIVERY("delivery", "外卖", R.drawable.ic_category_delivery),
    COFFEE("coffee", "咖啡茶饮", R.drawable.ic_category_coffee),
    SNACKS("snacks", "零食甜点", R.drawable.ic_category_snacks),
    GROCERIES("groceries", "买菜生鲜", R.drawable.ic_category_groceries),
    SUPERMARKET("supermarket", "商超便利", R.drawable.ic_category_supermarket),
    TAXI("taxi", "打车网约", R.drawable.ic_category_taxi),
    CYCLING("cycling", "共享单车", R.drawable.ic_category_cycling),
    RAIL("rail", "火车高铁", R.drawable.ic_category_rail),
    FLIGHT("flight", "机票航班", R.drawable.ic_category_flight),
    FUEL("fuel", "加油充电", R.drawable.ic_category_fuel),
    PARKING("parking", "停车过路", R.drawable.ic_category_parking),
    AUTO_SERVICE("auto_service", "用车维保", R.drawable.ic_category_auto_service),
    RENT("rent", "房租房贷", R.drawable.ic_category_rent),
    UTILITIES("utilities", "水电燃气", R.drawable.ic_category_utilities),
    TELECOM("telecom", "话费宽带", R.drawable.ic_category_telecom),
    PROPERTY("property", "物业维修", R.drawable.ic_category_property),
    FURNITURE("furniture", "家具家电", R.drawable.ic_category_furniture),
    CLEANING("cleaning", "家政清洁", R.drawable.ic_category_cleaning),
    CLOTHING("clothing", "服饰鞋包", R.drawable.ic_category_clothing),
    BEAUTY("beauty", "美妆护肤", R.drawable.ic_category_beauty),
    HAIRCUT("haircut", "理发美容", R.drawable.ic_category_haircut),
    ELECTRONICS("electronics", "数码电子", R.drawable.ic_category_electronics),
    OFFICE("office", "办公文具", R.drawable.ic_category_office),
    HOSPITAL("hospital", "看病门诊", R.drawable.ic_category_hospital),
    MEDICINE("medicine", "买药保健", R.drawable.ic_category_medicine),
    DENTAL("dental", "牙科口腔", R.drawable.ic_category_dental),
    INSURANCE("insurance", "商业保险", R.drawable.ic_category_insurance),
    FITNESS("fitness", "运动健身", R.drawable.ic_category_fitness),
    TUITION("tuition", "学费课程", R.drawable.ic_category_tuition),
    BOOKS("books", "书籍资料", R.drawable.ic_category_books),
    CHILDREN("children", "母婴育儿", R.drawable.ic_category_children),
    PET("pet", "宠物用品", R.drawable.ic_category_pet),
    GAMES("games", "游戏", R.drawable.ic_category_games),
    MERCH("merch", "周边", R.drawable.ic_category_merch),
    CINEMA("cinema", "电影演出", R.drawable.ic_category_cinema),
    SUBSCRIPTION("subscription", "会员订阅", R.drawable.ic_category_subscription),
    HOTEL("hotel", "酒店住宿", R.drawable.ic_category_hotel),
    SIGHTSEEING("sightseeing", "景点门票", R.drawable.ic_category_sightseeing),
    GIFTS("gifts", "礼品人情", R.drawable.ic_category_gifts),
    PACKET_OUT("packet_out", "发出红包", R.drawable.ic_category_packet_out),
    SUPPORT("support", "家庭赡养", R.drawable.ic_category_support),
    CHARITY("charity", "捐赠公益", R.drawable.ic_category_charity),
    FEES("fees", "手续费利息", R.drawable.ic_category_fees),
    TAX("tax", "税费罚款", R.drawable.ic_category_tax),
    EXPRESS("express", "快递邮寄", R.drawable.ic_category_express),
    SERVICE("service", "维修服务", R.drawable.ic_category_service),
    OVERTIME("overtime", "加班补贴", R.drawable.ic_category_overtime),
    COMMISSION("commission", "提成返点", R.drawable.ic_category_commission),
    FREELANCE("freelance", "兼职劳务", R.drawable.ic_category_freelance),
    ROYALTY("royalty", "稿费版权", R.drawable.ic_category_royalty),
    RENT_INCOME("rent_income", "租金收入", R.drawable.ic_category_rent_income),
    INTEREST("interest", "存款利息", R.drawable.ic_category_interest),
    INVESTMENT("investment", "投资收益", R.drawable.ic_category_investment),
    DIVIDEND("dividend", "股息分红", R.drawable.ic_category_dividend),
    RESALE("resale", "闲置转卖", R.drawable.ic_category_resale),
    REBATE("rebate", "返现补贴", R.drawable.ic_category_rebate),
    REIMBURSEMENT("reimbursement", "报销到账", R.drawable.ic_category_reimbursement),
    GIFT_INCOME("gift_income", "礼金收入", R.drawable.ic_category_gift_income),
    PACKET_IN("packet_in", "收到红包", R.drawable.ic_category_packet_in),
    FAMILY_INCOME("family_income", "亲友资助", R.drawable.ic_category_family_income),
    SCHOLARSHIP("scholarship", "奖学金助学", R.drawable.ic_category_scholarship),
    BENEFITS("benefits", "社保养老金", R.drawable.ic_category_benefits),
    SETTLEMENT("settlement", "理赔补偿", R.drawable.ic_category_settlement),
    PRIZE("prize", "奖励奖品", R.drawable.ic_category_prize);

    companion object {
        fun fromId(id: String): CategoryIcon = entries.firstOrNull { it.id == id } ?: OTHER
    }
}

@Composable
internal fun CategoryGlyph(iconId: String, modifier: Modifier = Modifier) {
    val customImage = remember(iconId) { decodeCategoryImage(iconId)?.asImageBitmap() }
    if (customImage != null) {
        Image(
            bitmap = customImage,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(4.dp)),
            contentScale = ContentScale.Crop,
        )
    } else {
        Icon(painterResource(CategoryIcon.fromId(iconId).drawable), contentDescription = null, modifier = modifier)
    }
}

internal fun categoryIconDrawable(context: Context, iconId: String, presetTint: Int): Drawable? =
    decodeCategoryImage(iconId)?.let { BitmapDrawable(context.resources, it) }
        ?: ContextCompat.getDrawable(context, CategoryIcon.fromId(iconId).drawable)?.mutate()?.apply {
            setTint(presetTint)
        }

