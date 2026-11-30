package com.ledgerpay.common.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PageResponseTest {

    @ParameterizedTest(name = "{0} items in pages of {1} = {2} page(s)")
    @CsvSource({"0, 10, 0", "1, 10, 1", "10, 10, 1", "11, 10, 2", "21, 10, 3", "5, 1, 5"})
    void of_computesTotalPages(long totalElements, int size, int expectedPages) {
        PageResponse<String> page = PageResponse.of(List.of(), 0, size, totalElements);

        assertThat(page.totalPages()).isEqualTo(expectedPages);
    }

    @Test
    void of_keepsContentAndPagingNumbers() {
        PageResponse<String> page = PageResponse.of(List.of("a", "b"), 2, 20, 42);

        assertThat(page.content()).containsExactly("a", "b");
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalElements()).isEqualTo(42);
    }

    @Test
    void map_convertsItemsAndKeepsPagingNumbers() {
        PageResponse<Integer> numbers = PageResponse.of(List.of(1, 2, 3), 0, 3, 7);

        PageResponse<String> texts = numbers.map(n -> "#" + n);

        assertThat(texts.content()).containsExactly("#1", "#2", "#3");
        assertThat(texts.totalElements()).isEqualTo(7);
        assertThat(texts.totalPages()).isEqualTo(3);
    }

    @Test
    void content_isADefensiveCopyAndCannotBeModified() {
        List<String> source = new ArrayList<>(List.of("a"));
        PageResponse<String> page = PageResponse.of(source, 0, 10, 1);

        source.add("b");

        assertThat(page.content()).containsExactly("a");
        assertThatThrownBy(() -> page.content().add("c")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void constructor_invalidNumbers_areRejected() {
        assertThatThrownBy(() -> new PageResponse<>(List.of(), -1, 10, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageResponse<>(List.of(), 0, 0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageResponse<>(List.of(), 0, 10, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PageResponse.of(List.of(), 0, 0, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageResponse<>(null, 0, 10, 0, 0)).isInstanceOf(NullPointerException.class);
    }
}
