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
    BILL("bill", "账单", R.drawable.ic_category_bill);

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

