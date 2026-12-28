package quiz;

import objectview.Viewable;
import objectview.group.ViewableGroup;

import java.util.List;
import java.util.Objects;
import java.util.Collection;
import java.util.Set;

/** Categorize uses the selected group's immediate subgroups. */
public final class QuizCategories {
    public static final String NEEDS_SUBGROUPS = "Select a group with at least two non-empty subgroups that do not "
            + "contain the entire class.";

    private QuizCategories() { }

    public record Category(ViewableGroup<?> group, List<Viewable> members) { }

    public static List<Category> of(ViewableGroup<?> root, int classSize) {
        if (root == null) return List.of();
        return root.getChildren().stream().map(child -> new Category(child, child.getMembers().stream()
                .filter(Objects::nonNull).map(Viewable.class::cast).toList()))
                .filter(category -> !category.members().isEmpty() && category.members().size() < classSize)
                .toList();
    }

    public static List<Category> retainMembers(List<Category> categories, Collection<Viewable> shortlist) {
        var eligible = Set.copyOf(shortlist);
        return categories.stream()
                .map(category -> new Category(category.group(), category.members().stream().filter(eligible::contains).toList()))
                .filter(category -> !category.members().isEmpty())
                .toList();
    }
}
