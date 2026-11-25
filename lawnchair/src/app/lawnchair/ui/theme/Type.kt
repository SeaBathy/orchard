/*
 * Copyright 2021, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.android.launcher3.R

// Orchard: Inter (bundled, OFL) is the closest open font to the reference design's SF Pro; used at reference sizes.
val InterFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semi_bold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)
private val material = Typography()
private val base = Typography(
    displayLarge = material.displayLarge.copy(fontFamily = InterFontFamily),
    displayMedium = material.displayMedium.copy(fontFamily = InterFontFamily),
    displaySmall = material.displaySmall.copy(fontFamily = InterFontFamily),
    headlineLarge = material.headlineLarge.copy(fontFamily = InterFontFamily),
    headlineMedium = material.headlineMedium.copy(fontFamily = InterFontFamily),
    headlineSmall = material.headlineSmall.copy(fontFamily = InterFontFamily),
    titleLarge = material.titleLarge.copy(fontFamily = InterFontFamily),
    titleMedium = material.titleMedium.copy(fontFamily = InterFontFamily),
    titleSmall = material.titleSmall.copy(fontFamily = InterFontFamily),
    bodyLarge = material.bodyLarge.copy(fontFamily = InterFontFamily),
    bodyMedium = material.bodyMedium.copy(fontFamily = InterFontFamily),
    bodySmall = material.bodySmall.copy(fontFamily = InterFontFamily),
    labelLarge = material.labelLarge.copy(fontFamily = InterFontFamily),
    labelMedium = material.labelMedium.copy(fontFamily = InterFontFamily),
    labelSmall = material.labelSmall.copy(fontFamily = InterFontFamily),
)
val Typography = Typography(
    displayLarge = base.displayLarge,
    displayMedium = base.displayMedium,
    displaySmall = base.displaySmall,
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
    labelLarge = base.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    labelMedium = base.labelMedium,
    labelSmall = base.labelSmall,
)
