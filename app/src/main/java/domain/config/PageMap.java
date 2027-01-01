package domain.config;

import domain.datasource.text.PageLinkMap;

import java.util.Objects;

/** A named pair of link rules for a linked list: the Entry link rule and the Profile link rule. */
public record PageMap(String name, PageLinkMap.Rules rules) {
    public PageMap {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Enter a page map name.");
        name = name.strip();
        Objects.requireNonNull(rules);
    }

    public PageMap withName(String next) { return new PageMap(next, rules); }

    public PageMap withRules(PageLinkMap.Rules next) { return new PageMap(name, next); }

    @Override public String toString() { return name; }
}
