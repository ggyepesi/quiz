---
description: How authored configuration is shown and edited — what a control may claim, and what a blank means
paths:
  - "app/src/main/java/**/workbench/**/*.java"
  - "app/src/main/java/**/query/swing/**/*.java"
  - "app/src/main/java/**/transform/ui/**/*.java"
---

# Showing configuration

`ui-viewables.md` governs how DOMAIN DATA is shown. This one governs how the model's own
configuration is shown and edited. Every rule below is a defect that shipped, and most of
them agreed with the truth for a while first.

## Blank means unset, and nothing else

**A control shows what is configured, or says which of several things it cannot show.**

A construct with modes is the recurring case: a control that knows one mode renders the
others as empty, and empty reads as *unset*. A class named by the template
`{laureates} — {category}` showed an empty display-name field — which is exactly what
LABEL mode looks like — and the code even carried a guard preserving "a template it
cannot display or edit". Where a control genuinely cannot edit a value, show the value
and close the control; do not show nothing.

## Ask the question the rest of the system asks

**A panel reads the same predicate the validator, the compiler and the server read.**

The subject of a statement has three authored routes; the editor asked about one and
reported a generating domain as unconfigured. The web already knew an owned part is never
a top-level instance; the viewer listed 989 of them beside the classes they belong to. A
second spelling of one question answers differently eventually — derive the yes/no from
the same method that answers the detailed form (`hasStatementSubjectBinding` delegates to
`subjectDestination`), rather than walking the model again.

Explain a setting where it is authored. An execution prompt explains the current decision
and its evidence; it can point to the owning setting and show the same applied description
read-only, but should not write its own explanation of the class or policy.

## A Swing control's selection is never the stored configuration

A multi-select list replaces its selection on a plain click, so clicking a row to READ it
rewrote the class — on Nobel, turning a two-part key into a one-part key from a gesture
that looked like looking. A `JComboBox` selects its first item the moment one is added, so
`Add` acted on something nobody chose. Use `OrderedChoiceList`: the list HOLDS the choice,
selecting a row only says what Remove would take, and a null entry leads the chooser so
"nothing chosen" is a state. `OneChoiceListConstructTest` fails on a fourth hand-written
copy — its tell is a list model and a combo over the SAME type held as fields.

## Configured children are visible children

When a construct contains several configured recipes, routes, sources, steps or similar
children, show the container and every child explicitly in one ordered list or tree. A combo
may choose the kind of child an explicit Add command will create; it must never stand in for
the collection or hide the configured children. Selecting a child inspects or edits that child.
Running a child runs only that child, and its result stays beneath that child. A result container
shows the discovered members so the reader can select what to accept. The same configured-child
component and the same action/result navigator implement this pattern wherever it appears.

## One result in one place; one question over one walk

Two views of one result disagree about how it looks — a sample rendered in a tab AND a
window differed in size, layout and count. Two counts of one thing disagree about how
many: section headings counted what a reference walk reached while the title counted
roots, so a title said sixteen beside a section saying eight. `ObjectQueryResult.byType()`
is the one traversal; counts and headings both come off it.

A panel too crowded where it is docked is moved, not duplicated: `process.swing.DetachablePanel`
reparents the same component into a project-owned window and back (#585), so its selection,
scroll and results survive and the result still has one place. Closing the window returns it;
its size is remembered for the session only. Don't hand-build another pop-out window.

## Enablement combines; it never overwrites

`SwingQueryRunner` answers *is something running* and disables every run button; a panel
answers *can this be done with what is selected*. Neither may answer for the other. Re-ask
availability after the runner's blanket toggle, and have availability honour the run state
— fixing one direction alone re-enabled a button in the middle of its own run.

## A control that can never be filled should not exist

A "SPARQL" tab was cleared in three places and filled in none. The query text already
lives on the log node, which renders as a link that opens the Wikidata Query Service on
that exact query. Better than an empty tab is no tab; better than a second copy is the
one that exists.

## A kind, a mode or a role is stored

See directive 13. `classKind` was stored for two of its four values and recomputed for the
other two, so a class could not be a statement class until it had a property — and the
editor that picks the property is the one you reach by being a statement class.
`ClassKindIsStoredNotDerivedTest` holds it, including that the shipped models say which
kind they are rather than leaving it to be inferred.

**Group** is an explicit choice on the class even before it has fields. It describes what
its instances represent, while the class kind governs their production. Choosing **Group**
opens the membership settings. The reader can select an existing list of entities or
declare one by entering its field name and member class in the same editor. The field choices
include fields inherited from the superclass currently selected in the editor. Automatic
selection of an existing field requires a single eligible option. Applying the class
declares the group and any new field together.

## Field count is explicit; sampling only inspects

A field stores either one value or a list. Sampling a few datasource rows cannot prove that a
property is globally single-valued, and an unresolved "Auto-detect" was compiled as single when
sampling found nothing. The field editor therefore asks **Single value** or **List** directly.
Sampling shows values for members that carry the property; it never changes the field.

## Nested field choices stay connected and reversible

Search, Sort and View use the same nested-field editor rule. A selected value activates
every owner on its path. An inline object or object collection is a branch switch, not a
value endpoint, and cannot be active without a selected nested field; raw values,
raw-value collections and scalar navigation references may be endpoints. A scalar reference
has no disclosure control because no configured child field renders inline. An object
collection still discloses the projection of its members.

Unticking an owner suppresses its configured subtree rather than deleting it. The saved
descendant checks remain visible, light grey, editable and persisted, and reticking the owner
restores them. Editing a suppressed descendant changes the remembered list without reticking
the owner; removing individual descendant checks is the forget operation. A checked descendant
behind an unchecked owner must never look active or silently enter the effective configuration.
A manual configuration may continue through a cycle to any requested depth. The editor reveals
each next level lazily; inspecting it is not a model change. Only an untouched automatic default
may inherit an ancestor projection.

## Structure and population are different rows

Which field receives an end is STRUCTURE and the model owns it; which entities may occupy
that end is POPULATION and the domain owns it; what a value at that end IS once acquired
is its class and datatype, authored on the receiving field. Three facts, three rows, each
saying which it is — shown as one, "Not configured" and "Anything" read as contradicting
each other when they answer different questions.

**Put each row where it is authored.** The triple editor asks only which subjects,
property and objects define the population. “Goes into field” and “Modelled as” belong
to field configuration; repeating them read-only inside the triple makes a Source
subject restate itself and makes a query-only object look like a stored field.

**A population rule does not declare instance fields.** A relation used to find class
members may also be useful as a displayed or grouping field, but that is a separate,
explicit field choice. Applying a population triple must never silently add `type`,
`target`, or any other field to the class.

## A subclass sits under its declared base

The project tree puts a class under its declared base's **Subclasses** branch, resolved by the
base's declaration id or name. An imported base is shown, marked read-only, so its subclasses
have somewhere to sit. The outline never infers inheritance from instances. A class whose base
is missing or part of a cycle stays at the top level, so the editor can still reach and repair it.

## Auxiliary windows belong to one open project

Generated instances, statements, graphs, admission evidence, explorer/guide views,
collision inspection and query logs describe the domain or model that opened them. Replacing
that project closes all of those windows through one project-replacement boundary. Query-log
rows and their save destination are cleared too; reopening a tool in the new project must
never reveal or save the previous project's data.
