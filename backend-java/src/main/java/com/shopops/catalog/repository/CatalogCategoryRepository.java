package com.shopops.catalog.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
public class CatalogCategoryRepository {
    private final JdbcTemplate jdbcTemplate;

    public CatalogCategoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<CatalogRows.CategoryRow> listActiveCategories() {
        return jdbcTemplate.query(
                "SELECT id, name, parent_id, sort_no, status FROM categories "
                        + "WHERE status = 'ACTIVE' ORDER BY sort_no ASC, id ASC",
                (rs, rowNum) -> new CatalogRows.CategoryRow(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("parent_id"),
                        rs.getInt("sort_no"),
                        rs.getString("status")));
    }

    /**
     * Returns the category itself plus all descendants. Empty set if the category does not exist,
     * so callers can return an empty page without broadening the filter.
     */
    public Set<String> resolveSubtreeIds(String categoryId) {
        List<CategoryEdge> edges = jdbcTemplate.query(
                "SELECT id, parent_id FROM categories",
                (rs, rowNum) -> new CategoryEdge(rs.getString("id"), rs.getString("parent_id")));
        Map<String, List<String>> children = new HashMap<>();
        boolean exists = false;
        for (CategoryEdge edge : edges) {
            if (edge.id().equals(categoryId)) {
                exists = true;
            }
            if (edge.parentId() != null) {
                children.computeIfAbsent(edge.parentId(), ignored -> new ArrayList<>()).add(edge.id());
            }
        }
        if (!exists) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(categoryId);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!result.add(current)) {
                continue;
            }
            for (String child : children.getOrDefault(current, List.of())) {
                if (!result.contains(child)) {
                    queue.addLast(child);
                }
            }
        }
        return result;
    }

    private record CategoryEdge(String id, String parentId) {
    }
}
