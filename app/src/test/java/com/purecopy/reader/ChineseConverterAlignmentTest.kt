package com.purecopy.reader

import com.purecopy.reader.core.text.ChineseConverter
import org.junit.Assert.assertEquals
import org.junit.Test

class ChineseConverterAlignmentTest {

    @Test
    fun keepsMappingsAlignedAfterTheFirstStrayEntry() {
        assertEquals(
            "纱纸级纷纭素纺索紧紫",
            ChineseConverter.toSimplified("紗紙級紛紜素紡索緊紫")
        )
    }

    @Test
    fun keepsMappingsAlignedAfterTheSecondStrayEntry() {
        assertEquals(
            "阈阌阒板暗闱阔阕阑阇阗",
            ChineseConverter.toSimplified("閾閿闃闆闇闈闊闋闌闍闐")
        )
    }
}
