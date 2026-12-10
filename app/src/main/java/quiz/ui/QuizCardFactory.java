package quiz.ui;

import objectview.render.Card;
import objectview.render.RenderContext;
import objectview.field.FieldPath;
import objectview.viewconfig.ViewConfig;
import objectview.Viewable;

import java.util.ArrayList;
import java.util.Collection;

/**
 * The single desktop construction path for quiz Cards. It applies presentation
 * policy to a defensive ViewConfig copy and supplies a consistent render
 * context, while leaving selection styling and click handling to callers.
 */
public final class QuizCardFactory {
    private final Collection<? extends Viewable> quizContext;
    private java.util.function.Function<Viewable, objectview.field.FieldSchema>
            fieldSchemas = ignored -> null;

    public QuizCardFactory(Collection<? extends Viewable> quizContext) {
        this.quizContext = quizContext == null ? java.util.List.of() : quizContext;
    }

    private java.util.function.Function<String, objectview.field.FieldSchema>
            typeSchemas = ignored -> null;

    private RenderContext.ReferenceOpener referenceOpener;

    /** Follows links to other domains; a link within the quiz stays with the card. */
    public void setReferenceOpener(RenderContext.ReferenceOpener opener) {
        referenceOpener = opener;
    }

    public void setSchemas(
            java.util.function.Function<Viewable, objectview.field.FieldSchema> valueSchemas,
            java.util.function.Function<String, objectview.field.FieldSchema> typeSchemas) {
        fieldSchemas = valueSchemas == null ? ignored -> null : valueSchemas;
        this.typeSchemas = typeSchemas == null ? ignored -> null : typeSchemas;
    }

    public Card create(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardRole role) {
        return create(viewable, sourceConfig,
                QuizCardPresentation.forRole(role), null);
    }

    /** A card for an assembled quiz key: the collections and references on the
     * paths that produced the key start open, so the selected values are visible
     * rather than behind a collapsed "field (N)" header. */
    public Card create(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardRole role,
            Collection<? extends Viewable> localContext,
            java.util.List<FieldPath> reveal) {
        return create(viewable, sourceConfig,
                QuizCardPresentation.forRole(role), localContext, reveal);
    }

    public Card create(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardRole role,
            Collection<? extends Viewable> localContext) {
        return create(viewable, sourceConfig,
                QuizCardPresentation.forRole(role), localContext);
    }

    public Card create(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardPresentation presentation,
            Collection<? extends Viewable> localContext) {
        return create(viewable, sourceConfig, presentation, localContext,
                java.util.List.of());
    }

    public Card create(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardPresentation presentation,
            Collection<? extends Viewable> localContext,
            java.util.List<FieldPath> reveal) {
        if (viewable == null) {
            throw new IllegalArgumentException("Quiz card needs a Viewable");
        }
        if (presentation == null) {
            throw new IllegalArgumentException("Quiz card presentation is required");
        }

        ViewConfig config = configurationFor(
                viewable, sourceConfig, presentation);
        Collection<? extends Viewable> contextItems = localContext != null
                ? localContext
                : presentation.useQuizContext() ? quizContext : java.util.List.of();
        RenderContext context = new RenderContext(contextItems);
        context.setFieldSchemaResolver(fieldSchemas);
        context.setTypeSchemaResolver(typeSchemas);
        context.setReferenceOpener(referenceOpener);
        if (reveal != null) {
            for (FieldPath path : reveal) context.revealPath(viewable, path);
        }

        return new Card(
                Card.identitySetOf(),
                Card.identitySetOf(),
                context,
                true,
                viewable,
                config,
                presentation.fill(),
                FieldPath.ROOT);
    }

    /**
     * Exposed for deterministic tests and for non-Card renderers that need the
     * exact same desktop presentation policy.
     */
    public ViewConfig configurationFor(
            Viewable viewable,
            ViewConfig sourceConfig,
            QuizCardPresentation presentation) {
        ViewConfig config = sourceConfig == null
                ? ViewConfig.of(viewable == null ? null : viewable.getClass())
                : sourceConfig.copy();
        if (presentation.disableConfigListeners()) {
            config.setAddListener(false);
        }
        switch (presentation.mediaSize()) {
            case FULL -> setThumbRecursively(config, false);
            // Existing LIST/ABCD answer cards set thumbnail mode at the root;
            // explicit nested choices remain authoritative.
            case THUMBNAIL -> config.setThumb(true);
            case PRESERVE -> {
                // Keep the field-level choices made in ViewConfigEditor.
            }
        }
        return config;
    }

    private static void setThumbRecursively(ViewConfig config, boolean thumb) {
        if (config == null) {
            return;
        }
        config.setThumb(thumb);
        for (ViewConfig child : config.getFields().values()) {
            setThumbRecursively(child, thumb);
        }
    }
}
