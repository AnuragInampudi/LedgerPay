package com.ledgerpay.common.api;

import java.util.List;
import java.util.function.Function;

/**
 * One page of a larger list, as returned by every paginated endpoint.
 *
 * <p>It is generic: {@code PageResponse<AccountResponse>}, {@code PageResponse<PaymentResponse>}...
 * share this one class. We return our own record instead of Spring Data's {@code Page} so that the
 * JSON shape is ours to control and does not change when the framework changes.
 *
 * @param content       the items of this page (never null, unmodifiable)
 * @param page          zero-based page number
 * @param size          requested page size
 * @param totalElements number of items across all pages
 * @param totalPages    number of pages
 * @param <T>           type of the items
 */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public PageResponse {
        if (page < 0) {
            throw new IllegalArgumentException("page must not be negative");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1");
        }
        if (totalElements < 0) {
            throw new IllegalArgumentException("totalElements must not be negative");
        }
        // Defensive copy: the caller cannot change our list later through its own reference.
        content = List.copyOf(content);
    }

    /** Creates a page and works out {@code totalPages} from the total and the page size. */
    public static <T> PageResponse<T> of(List<T> content, int page, int size, long totalElements) {
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1");
        }
        // Integer "round up" division: 21 items in pages of 10 is 3 pages.
        int totalPages = (int) ((totalElements + size - 1) / size);
        return new PageResponse<>(content, page, size, totalElements, totalPages);
    }

    /**
     * Converts every item, keeping the paging numbers. Typical use: entity page to response page.
     *
     * <p>The wildcards follow "producer extends, consumer super": the function may accept any
     * supertype of T and may return any subtype of R.
     */
    public <R> PageResponse<R> map(Function<? super T, ? extends R> mapper) {
        List<R> mapped = content.stream().<R>map(mapper).toList();
        return new PageResponse<>(mapped, page, size, totalElements, totalPages);
    }
}
