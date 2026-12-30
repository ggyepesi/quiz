---
description: How domain data is shown — one look and one set of affordances across every panel
paths:
  - "app/src/main/java/**/workbench/**/*.java"
  - "app/src/main/java/**/ui/**/*.java"
  - "app/src/main/java/**/swing/**/*.java"
  - "objectview/src/main/java/objectview/render/**/*.java"
  - "objectview/src/main/java/objectview/table/**/*.java"
  - "objectview/src/main/java/objectview/view/**/*.java"
---

# Showing domain data

**Wherever a panel lists domain data, model the rows as `Viewable`s and render them through the
shared machinery — never a hand-built `JTable`/`JList` for that one screen.**

Every bespoke table re-invents what the shared path already has: search, field configuration,
sorting, links, selection, virtualization, copy. Each one then drifts, so the same data feels
like a different application depending on which panel you opened. The trigger case: Property
Discovery's results had no search box, because they were a `JTable` rather than Viewables.

## How

- Give the row type a small `Viewable` (`WikidataPropertyViewable`,
  `DiscoveredPropertyViewable`), then render through `objectview.view.SearchableView`:

  ```java
  SearchableView.builder(rows)
          .type(RowViewable.class)
          .mode(RenderingMode.TABLE)              // or CARD; the user can switch
          .valueLinker(WikidataLinks.valueLinker())
          .selectionListener(selected -> …)
          .hiddenFields(columnsNothingCanFill)
          .build();
  ```

  `CachedPropertyViewablePanel` and `PropertyDiscoveryPanel` are the worked examples.

- **Per-row buttons are what a bespoke table was bought for.** Use global buttons acting on the
  selected row instead: fewer widgets, and the actions stay legible as the row set grows.

- **What a field IS decides its column, and the declared Java type decides its kind.** A media
  value is a `MediaValue` field, text is a `String` field; one `Object` column that is an image
  on some rows and text on others classifies as UNKNOWN and loses search, sort and config.

- **Anything the row merely carries is `@Hidden`.** Every reflectively reachable field is view
  data, so a stored source record renders as one cell repeating the whole row.

- **A column no row can fill is not shown** — pass it in `hiddenFields`. A column standing empty
  down every row reads as something missing.

- **Render links wherever feasible.** QIDs, PIDs and URLs are clickable everywhere; supply
  `WikidataLinks.valueLinker()` rather than adding a second, near-duplicate URL column.

- **Keep the painted-row rendering** (drag-to-select text blocks, virtualization for large
  sets). This rule is about WHAT is rendered; that is about HOW. Don't change the card look.
  The text field's **Read full text…** menu opens its exact value in a selectable, scrollable
  reader without changing the card. In each owning window, the same instance and field opens
  one reader, titled with the instance and field. Linked passages keep their authored links;
  hovering a link still names its destination, not a different action.
  An accepted passage may show its configured reference field's unambiguous names as
  instance links, without changing the stored text or creating references. Such a link uses
  ordinary card navigation. Following a reader link puts the reader aside without closing
  it. Back raises it at its previous scroll position; if it was closed, Back resolves the
  original card by identity.
  A quiz can opt out of instance links in its prompt or answer text, independently.
  The shared renderer keeps the words and external URLs; the choice does not change quiz
  keys, domain data, or any other view.

- **Large inline collections stay on the shared virtualized path too.** Expanding one parent
  must not create one UI component per member. Live appends update only the new suffix and the
  containing field's count; they do not rescan or relayout all prior members.

- **Render `ViewConfig` literally and recursively.** Unticked fields contribute nothing. A
  selected object with no selected children contributes its field name. A selected DISPLAY
  field has one painted occurrence: the object's caption, carrying that DISPLAY field's path
  and value for search/highlighting; it is never repeated as a body row. A collection with one
  member shows that member under the field name with its normal link or disclosure. Other
  collections show `field name (size)` and build their members on expansion.
  View Config's **Show empty fields** is off by default. When off, it suppresses
  selected blank text and collections/maps with no present member through this same shared decision path,
  without suppressing a non-null reference. A declared collection with no stored value
  renders with a zero count when the toggle is on. Initial expansion is independent presentation policy, one rule for every
  layout (`Disclosure.initiallyOpen`, #398): each expand opens exactly one level — nested
  objects and collections start folded under their caption or field name, and a caption-less
  collection member shows itself. A view may name paths that
  open with their owner (`RenderContext.setOpensWithOwner`, e.g. the query log's `steps`);
  that is the rule's input, not an exception in it, and no renderer decides it alone.
  A modeled field can choose **Inline details** to open with its owner through the same
  disclosure rule. Its default nested selection includes the detail fields and leaves the
  nested DISPLAY and derived owner reference unticked. A collection opens to its ordinary
  labelled members. When an inline-details field reads an inverse, its default shows the
  related instance links and details and leaves the field pointing back to the owner unticked.
  Explicit View Config ticks still apply.
  A map starts at its field name and count even when it has a single entry.
  Opening it shows the keys. A key's disclosure opens its selected details separately
  from its navigation link. Inline details on a map selects the default detail fields
  while the map and its keyed details start closed.
  A root card is that rule's root occurrence, in the same choice store; whether roots start
  open or as captions only is the view config's `rootsFolded`, set by View Config's
  **Top-level cards: captions only** (#407). More than one level at once is the explicit
  **Expand all below** / **Collapse all below** on one node. **Collapse all below** keeps
  that node's own state and folds its nested disclosures. Reopening one opens one level.
  A scalar reference to an object already shown as a top-level card is navigation only.
  Members of an explicitly expanded object collection remain that collection's configured
  projection: top-level registration must not suppress their selected child fields. A
  reference member whose target has a top-level card keeps the projection and navigates from
  its caption; the disclosure glyph independently expands or collapses that projection.
  `@Inline`, `@Reference`, dynamic/reflected backing, and card/table layout are presentation
  choices and must not alter those semantics.

## objectview stays generic

`objectview` must know nothing about Wikidata or any app concept. App knowledge enters through
annotations and contracts it already understands (`@Link`, `@Hidden`, `MediaValue`,
`RenderContext.valueLinker`). A change that teaches one layout something new must teach every
layout the same thing, or a card and a table will disagree about the same value.

An ObjectView group may declare that its structural children start expanded. Group-tree
rendering honors that declaration everywhere; ordinary authored and facet groups remain folded.
Within one sibling set, independently produced leaf groups are outlined below their unique
smallest strict member superset. Authored nesting remains unchanged; empty, equal and ambiguous
member sets remain siblings.
The group outline searches and optionally orders captions only; heterogeneous group classes do
not create a synthetic shared field configuration. The selected group's parallel member view is
still an ordinary `SearchableView` and owns the full Search/Sort/View controls for those members.
Click a group caption to select it. Use the disclosure arrow to expand or collapse its branch.
Group outlines and workbench action trees use ObjectView's group tree. A result group's
members are the actual rows in its result view. The tree counts those members and places the
count first in workbench navigation so it stays visible in a narrow outline.
Membership evidence, when retained, is a read-only field of the group. The **Members** tab
shows its source link once above the corresponding member rows. The evidence is available
without making a datasource request. A group accepted from a Wikipedia pair preview keeps
its exact revision under **Group source**, both in the working project and after saving.
For a category-populated group, **Group source** shows the configured category only
when the group's article has retained evidence for that category. This explains the
group's inclusion, independently of its member count or their evidence. **Member
sources** explains what the saved source checks found, including a missing configured
infobox row. A check that did not complete is not an empty result; an infobox check
does not stand for a search of the whole article.

The instances viewer opts into ObjectView's shared tab layout with four panel slots per
tab by default. A group takes two slots, keeping its outline and member pane side by side
with their divider controls. The member pane follows the selected group without a separate
Show instances action. Its heading names the group and the member class when the caller
has a declared class. That heading links to the ordinary description card when the group
has a description instance. A text description appears directly in the heading. In **Show
instances**, the pane has **Members**, plus **Children** when the selected group has child groups.
Each class keeps its own instance panel. An instance explicitly assigned to two classes
appears in both panels. **Show instances** adds one outline per member class with groups beside
those panels. Authored groups and groups from templates for that class share the outline. Its
top-level rows are the actual root groups. For example,
league and stadium groups share **Sport Team groups**, and **SportTeam** shows all team cards.
Links from **Members** go to the corresponding class panel. The **Children** tab navigates
between group nodes in the outline. When a membership policy decides the group list,
the source record shows its acquired values under the declared field name. The group's
**Members** tab shows the saved list with any curation applied.
A **Group template** chooses a class or named population for its group records. It
configures the member class and Members source independently of the outline. The outline can
read child links directly or derive them from parent links within the selected population.
Mammals uses the published Felidae and Canidae population for its Taxon groups and reads
`Taxon.parentTaxa` to place them. An ordinary description instance may have its own class
panel. An instance-backed group is identified by its description within the template.
A group whose record is the card shows the existing instance in the outline's **Card**
tab. Following a reference to it selects its node and opens that tab. The instances
viewer omits that card from its ordinary panel for the same class.
The **Description from** picker also offers single text fields. Equal captions share a
group within the same parent scope. A member class may explicitly add a **Member of** field
for a compatible template. The same loaded membership supplies the reverse links.
**Add member** and **Remove member** change direct membership in the open project.
**Accept** in evidence review saves the reviewed links and any new instances in the same action.
Following a group link reveals it in its outline.
**Focus on group** makes the selected group the outline's root and remembers it for
that project's group section. **Focus on common group** finds the lowest shared
group for the selected instances. With no instance selection, it uses members
of the current group and all its descendants. It uses every parent in the full
outline and offers a choice when several lowest groups qualify. Enabling focus makes the
host's cards selectable, several at once, since the window shares one selection.
Selected instances that are not members in the outline are ignored, and the status
says how many. **Open parent group**
widens the outline by one level. **Show full outline** temporarily restores the
whole tree, and **Clear focus** forgets the saved choice. Each keeps the selected
group visible.
Other multi-section hosts stay side by side unless they opt in.
A template's children and members are separate roles. Its child links (or parent links)
name the records that form child groups; its members are the referenced instances of its
member class. One record can be both, as a Gray wolf is a member of Canis and describes its
own node. Every outline row counts the distinct members held by that node and its
descendants. The Members tab follows the group's membership setting. A branch and its
instance remain independently navigable. The shared right
pane shows children and members as tabs with their own Search, Sort and View configuration.
A child caption selects that group in the outline. A member caption opens its main
instance card. The group still uses two panel slots.
A reference to a loaded instance stays clickable even when its class is unchecked.
Following it checks that class in **Classes shown**, reveals its tab, and focuses the card
through the existing navigation registry (#584). Hiding a class still excludes it from the
shared search until it is shown again. Instance tabs and hit-navigation tabs with search matches
get the same marker from their existing search engines, without re-running the search or changing tabs.
In a multi-instance view the shared search query follows the selected group's displayed children
or members and the selected decision tab of each graph result. Changing the instance page selects
a navigator on that page, and choosing a hit-navigation tab reveals its instance page. Search,
Sort and View Config open on the section selected in hit navigation. Clearing the search clears
the markers.
In Unified Workbench, the instances window shows published class panels and groups. **Show
only in groups** keeps the class's cards within their groups and its schema available for
references, while hiding the standalone class panel in the instances window, web app and QuizApp.
Build results show each graph's saved candidates, decisions and reasons. **Review graph decisions**
under **Build project** reopens the saved annotations for inspection and editing.
Following an instance link reveals the tab containing the destination card and raises its window.
When the tab strip overflows, bring the selected tab into view in its existing position.
Each followed link captures its originating tab and scroll position at the click, even if
the target is still loading. Successful links share one Back stack across domains and classes.
Back restores the most recent available location and raises its window. When a linked tab has
been rebuilt, it uses the original card's identity to restore the location. Expanding a field,
selecting a tab, navigating search hits, and showing the same project again leave the stack unchanged.
In the workbench, **To window** moves one whole section, including both panes of a group.
A detached instance panel belongs to the workbench so it can sit alongside the instances window.
A detached section has its own search and does not participate in the docked search. It stays
checked but disabled as **in window** in **Classes shown**. **Back to panel** (or closing the
window) returns the same section; the docked search applies to it again.

On an individual instance card, **To window** moves the same card into a scrollable window.
The desktop card's title menu and the web Browse card's title offer the action. Its original
place shows a compact **Show window** row while the card is detached. Scrolling past that row
keeps the window open. The desktop window stays on that instance, and its selection
highlight follows the current list selection. **Back to panel** or closing the window returns
the card.

**Show source fields** sits beside **Show empty fields** and **Top-level captions only**
in the instances display controls, including when a section moves to a window. An
individual card's window shows it beside **Back to panel**. They share the same source
field setting across the project's instances and linked-domain tabs.
The display controls use an **All tabs** heading only when they coordinate multiple
tabs. **Sort** applies each panel's own Sort configuration.

The shared **Show empty fields** control applies to every card view under the same
multi-instance host, including unchecked classes, nested tabs and
member cards. All use the same field-presence rule.

The shared multi-check field editor's **Select all shown** and **Deselect all shown**
act on the rows in the open outline. Expand a branch to include its nested rows in
the operation. Folded children retain their individual choices.

Instance-level datasource links appear together in the read-only **Sources**
collection. It projects the existing source descriptors and accepted-record
provenance; it is not part of the saved model or snapshot. The Wikidata entry also
shows the retained statements and relation route matches, with a hover explanation of
each route outcome. Captions read subject → property → object and link to the property
on the subject item's page. A single source shows its caption directly. Its details and
any collection of multiple sources follow the ordinary folded disclosure. Generated
and saved cards use the same local label and population-bound lookup. Field values and
group membership evidence keep their own provenance.
