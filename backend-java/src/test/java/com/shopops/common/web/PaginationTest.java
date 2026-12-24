package com.shopops.common.web;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaginationTest {

    @Test
    void defaultsArePageOneAndSizeTwenty() {
        PageQuery query = PageQuery.of(null, null);
        assertEquals(1, query.page());
        assertEquals(20, query.pageSize());
        assertEquals(0L, query.offset());
    }

    @Test
    void pageSizeOverOneHundredAndZeroPageAreRejected() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        Set<ConstraintViolation<PageQuery>> tooLarge = validator.validate(new PageQuery(1, 101));
        assertFalse(tooLarge.isEmpty());
        Set<ConstraintViolation<PageQuery>> zeroPage = validator.validate(new PageQuery(0, 20));
        assertFalse(zeroPage.isEmpty());
        assertTrue(validator.validate(new PageQuery(1, 100)).isEmpty());
    }

    @Test
    void pageResultKeepsMetadata() {
        PageResult<String> result = PageResult.of(java.util.List.of("a"), 1, PageQuery.of(2, 10));
        assertEquals(1, result.items().size());
        assertEquals(1, result.total());
        assertEquals(2, result.page());
        assertEquals(10, result.pageSize());
    }
}
