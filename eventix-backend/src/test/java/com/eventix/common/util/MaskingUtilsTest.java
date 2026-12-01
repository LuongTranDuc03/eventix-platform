package com.eventix.common.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MaskingUtilsTest {

    @Test
    void maskEmail_StandardAndShort() {
        assertThat(MaskingUtils.maskEmail("friend@gmail.com")).isEqualTo("fri***@gmail.com");
        assertThat(MaskingUtils.maskEmail("ab@gmail.com")).isEqualTo("a***@gmail.com");
        assertThat(MaskingUtils.maskEmail("a@gmail.com")).isEqualTo("***@gmail.com");
        assertThat(MaskingUtils.maskEmail(null)).isNull();
    }

    @Test
    void maskPhone_StandardAndShort() {
        assertThat(MaskingUtils.maskPhone("0901234123")).isEqualTo("090***123");
        assertThat(MaskingUtils.maskPhone("0912")).isEqualTo("0***2");
        assertThat(MaskingUtils.maskPhone("09")).isEqualTo("***");
        assertThat(MaskingUtils.maskPhone(null)).isNull();
    }
}

