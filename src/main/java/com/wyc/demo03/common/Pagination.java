package com.wyc.demo03.common;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

public final class Pagination {

    public static final int MAX_PAGE_SIZE = 100;

    private Pagination() {
    }

    public static <T> Page<T> bounded(int page, int size) {
        return new Page<>(Math.max(1, page), Math.max(1, Math.min(size, MAX_PAGE_SIZE)));
    }
}
