<script>
  import { onMount } from 'svelte';
  import { basicCred, getDimensions, getFields, getGroups, getQuizSetup, saveQuiz, typeLabel } from '$lib/api.js';
  import DomainClassPicker from '$lib/DomainClassPicker.svelte';
  import FieldPicker from '$lib/FieldPicker.svelte';
  import GroupTree from '$lib/GroupTree.svelte';
  import EditorCredentials from '$lib/quiz/EditorCredentials.svelte';
  import MapAppearance from '$lib/maps/MapAppearance.svelte';
  import { preferredClass } from '$lib/domainClassSelection.js';
  import { isTextualKind } from '$lib/fieldKinds.js';
  import { connectionFieldChoices, connectionRuleLabels, usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let domains = $state([]);
  let formats = $state([]);
  let type = $state('');
  let name = $state('');
  let mode = $state('');
  let size = $state();
  let fields = $state([]);
  let groupTree = $state(null);
  let group = $state('');
  let dimensions = $state([]);
  let promptFields = $state([]);
  let answerFields = $state([]);
  let cardFields = $state([]);
  let connectionRules = $state({});
  let hintField = $state('');
  let mapExtent = $state('');
  let mapAppearance = $state({ background: 'plain', placeNames: false });
  let hideQueryLinks = $state(false);
  let hideAnswerLinks = $state(false);
  let answerTab = $state('answers');
  let user = $state('builder');
  let password = $state('');
  let loading = $state(true);
  let loadingClass = $state(false);
  let saving = $state(false);
  let error = $state('');
  let saved = $state(null);
  let classRequest = 0;

  const domain = $derived(domains.find((entry) => entry.types.includes(type))?.name);
  const format = $derived(formats.find((entry) => entry.mode === mode));
  const connectionMode = $derived(usesConnectionFields(mode));
  const categorize = $derived(mode === 'CATEGORIZE');
  const supportsMaps = $derived(mode === 'ABCD' || mode === 'LIST');
  const storedFields = $derived(fields.filter((field) => !field.mapOptions));
  const mapClue = $derived(supportsMaps
    ? fields.find((field) => field.mapOptions && promptFields.includes(field.name))?.mapOptions : null);
  const currentGroup = $derived(group ? findNode(groupTree, group) : groupTree);
  const querySelection = $derived(connectionMode ? cardFields
    : promptFields.filter((path) => !hidden(path) && (supportsMaps || !fields.find((field) => field.name === path)?.mapOptions)));
  const connectionFields = $derived(Object.keys(connectionRules));
  const responseSelection = $derived(connectionMode ? connectionFields : answerFields.filter((path) => !hidden(path)));
  const ready = $derived(!loadingClass && querySelection.length > 0 &&
    (categorize ? currentGroup?.canCategorize : responseSelection.length > 0));

  onMount(async () => {
    try {
      const setup = await getQuizSetup();
      domains = setup.domains;
      formats = setup.formats;
      if (formats.length) selectMode(formats[0].mode);
      await selectClass(preferredClass(domains));
    } catch (failure) {
      error = failure.message;
    } finally {
      loading = false;
    }
  });

  function selectMode(next) {
    mode = next;
    size = formats.find((entry) => entry.mode === next)?.defaultSize;
    if (next !== 'CATEGORIZE' && findNode(groupTree, group)?.role === 'FACET') group = '';
    clearUsedHint();
  }

  async function selectClass(next) {
    const current = ++classRequest;
    type = next;
    groupTree = null;
    group = '';
    dimensions = [];
    fields = [];
    promptFields = [];
    answerFields = [];
    cardFields = [];
    connectionRules = {};
    hintField = '';
    mapExtent = '';
    mapAppearance = { background: 'plain', placeNames: false };
    answerTab = 'answers';
    error = '';
    saved = null;
    loadingClass = !!next;
    if (!next) return;
    try {
      const [available, groups, facets] = await Promise.all([
        getFields(next), getGroups(next), getDimensions(next)
      ]);
      if (current !== classRequest) return;
      if (!available) throw new Error('Could not read the fields for this class.');
      fields = available;
      groupTree = groups;
      dimensions = facets ?? [];
      const stored = available.filter((field) => !field.mapOptions);
      const query = stored.find((field) => ['image', 'images'].includes(field.kind)) ?? stored[0];
      const other = stored.filter((field) => field !== query);
      const answer = other.find((field) => isTextualKind(field.kind) || ['refs', 'list'].includes(field.kind)) ?? other[0];
      promptFields = query ? [query.name] : [];
      answerFields = answer ? [answer.name] : [];
      const caption = fields.find((field) => field.name === '@view:display') ?? query;
      cardFields = caption ? [caption.name] : [];
    } catch (failure) {
      if (current === classRequest) error = failure.message;
    } finally {
      if (current === classRequest) loadingClass = false;
    }
  }

  function findNode(node, fullName) {
    if (!node || !fullName || node.fullName === fullName) return node;
    for (const child of node.children ?? []) {
      const result = findNode(child, fullName);
      if (result) return result;
    }
    return null;
  }

  function hidden(path) {
    if (connectionMode) return connectionFields.some((edge) => contains(edge, path));
    if (categorize) return !!currentGroup?.categoryField && contains(currentGroup.categoryField, path);
    const segments = group.split('/');
    return dimensions.some((dimension) => segments.some((segment, i) =>
      i % 2 === 1 && segment === dimension.label && contains(dimension.path, path)));
  }

  function selectGroup(next) {
    group = next === groupTree?.fullName ? '' : next;
    clearUsedHint();
  }

  const contains = (parent, path) => path === parent || path.startsWith(`${parent}.`);
  const overlaps = (a, b) => contains(a, b) || contains(b, a);

  function canHint(field, path) {
    const used = categorize ? querySelection : [...querySelection, ...responseSelection];
    return !field.expandable && !hidden(path) && !used.some((selected) => overlaps(selected, path));
  }

  function clearUsedHint() {
    if (hintField && !canHint({}, hintField)) hintField = '';
  }

  function selectField(selection, path, checked) {
    return checked ? [...new Set([...selection, path])] : selection.filter((value) => value !== path);
  }

  function toggleQuery(path, checked) {
    if (connectionMode) {
      cardFields = selectField(cardFields, path, checked);
    } else {
      const map = fields.find((field) => field.name === path)?.mapOptions;
      if (map && checked) {
        const otherMaps = new Set(fields.filter((field) => field.mapOptions).map((field) => field.name));
        promptFields = promptFields.filter((selected) => !otherMaps.has(selected));
        mapExtent = map.defaultExtent;
        mapAppearance = { ...map.defaultAppearance };
      }
      promptFields = selectField(promptFields, path, checked);
      if (checked && !categorize) answerFields = selectField(answerFields, path, false);
    }
    clearUsedHint();
  }

  function toggleAnswer(path, checked) {
    answerFields = selectField(answerFields, path, checked);
    if (checked) promptFields = selectField(promptFields, path, false);
    clearUsedHint();
  }

  function chooseConnection(field, rule) {
    if (rule) {
      connectionRules[field] = rule;
      cardFields = cardFields.filter((path) => !contains(field, path));
    } else {
      delete connectionRules[field];
    }
    clearUsedHint();
  }

  async function save(event) {
    event.preventDefault();
    if (saving || !ready) return;
    saving = true;
    error = '';
    saved = null;
    try {
      saved = await saveQuiz({
        domain, quiz: { name, className: typeLabel(type), mode, group, size,
          ...(hintField ? { hintField } : {}),
          ...(hideQueryLinks ? { hideQueryLinks } : {}),
          ...(hideAnswerLinks && !connectionMode && !categorize ? { hideAnswerLinks } : {}),
          queryFields: querySelection,
          ...(mapClue ? { mapClue: { field: mapClue.field, extent: mapExtent,
            ...(mapClue.appearanceOptions?.backgrounds?.length ? { background: mapAppearance.background } : {}),
            ...(mapClue.appearanceOptions?.placeNames ? { placeNames: mapAppearance.placeNames } : {}) } } : {}),
          ...(connectionMode ? {
            connectionFields: connectionFields.filter((field) => connectionRules[field] === 'RELATION'),
            sharedValueFields: connectionFields.filter((field) => connectionRules[field] === 'SHARED_VALUE')
          } : categorize ? {} : { answerFields: responseSelection }) }
      }, basicCred(user, password));
    } catch (failure) {
      error = failure.message;
    } finally {
      saving = false;
    }
  }
</script>

<main>
  <h1>Configure quiz</h1>
  {#if loading}
    <p role="status">Loading quiz classes…</p>
  {:else if !domains.length && !error}
    <p>No saved domains have quiz classes.</p>
  {:else if domains.length}
    <form onsubmit={save}>
      <fieldset disabled={saving}>
        <DomainClassPicker {domains} {type} onselect={selectClass} />
        <div class="row">
          <label>Quiz name <input required maxlength="120" bind:value={name} /></label>
          <label>Quiz type
            <select value={mode} onchange={(event) => selectMode(event.currentTarget.value)}>
              {#each formats as option}<option value={option.mode}>{option.label}</option>{/each}
            </select>
          </label>
          {#if format}
            <label>{connectionMode ? 'Rounds' : mode === 'PAIRS' ? 'Pairs' : 'Questions'}
              <input type="number" min={format.min} max={format.max} required bind:value={size} />
            </label>
          {/if}
        </div>
        {#if loadingClass}
          <p role="status">Loading {typeLabel(type)} fields…</p>
        {:else}
          {#if groupTree?.children?.length}
            <section aria-label="Group">
              <h2>Group</h2>
              <div class="group-tree">
                <GroupTree node={groupTree} selected={group || groupTree.fullName} onSelect={selectGroup} selectFacets={categorize} />
              </div>
            </section>
          {/if}
          {#if fields.length}
            {#key `${type}:${connectionMode}:${categorize}`}
              <div class="field-panels">
                <section aria-label={connectionMode ? 'Card fields' : 'Query fields'}>
                  <h2>{connectionMode ? 'Card fields' : 'Query fields'}</h2>
                  <div class="fields">
                    <FieldPicker {type} initialFields={fields} label={connectionMode ? 'Card' : 'Query'}
                      selected={querySelection} onToggle={toggleQuery}
                      canSelect={(field, path) => !hidden(path) && (!field.mapOptions || supportsMaps)}
                      canExpand={(_, path) => !hidden(path)} />
                  </div>
                  <label class="inline"><input type="checkbox" bind:checked={hideQueryLinks} /> Hide links to instances</label>
                  {#if mapClue}
                    <label>Map extent
                      <select bind:value={mapExtent}>
                        {#each mapClue.extents as extent (extent.id)}
                          <option value={extent.id}>{extent.label}</option>
                        {/each}
                      </select>
                    </label>
                    <MapAppearance options={mapClue.appearanceOptions} appearance={mapAppearance}
                      onChange={(appearance) => { mapAppearance = appearance; }} />
                  {/if}
                </section>
                <section aria-label="Answer setup">
                  <div class="field-tabs" aria-label="Answer setup views">
                    <button type="button" aria-pressed={answerTab === 'answers'} onclick={() => answerTab = 'answers'}>
                      {connectionMode ? 'Connection fields' : 'Answer fields'}
                    </button>
                    <button type="button" aria-pressed={answerTab === 'hint'} onclick={() => answerTab = 'hint'}>
                      Hint{hintField ? ' ✓' : ''}
                    </button>
                  </div>
                  {#if answerTab === 'hint'}
                    <h2 class="sr-only">Hint field</h2>
                    <div class="fields">
                      <FieldPicker {type} initialFields={storedFields} label="Hint" selected={hintField ? [hintField] : []}
                        canSelect={canHint} onToggle={(path, checked) => hintField = checked ? path : ''} />
                    </div>
                  {:else if categorize}
                    <p class="hint">{currentGroup?.canCategorize
                      ? 'The selected group’s immediate subgroups supply the answers.'
                      : 'Select a group with at least two eligible subgroups.'}</p>
                  {:else if connectionMode}
                    <div class="fields">
                      {#each connectionFieldChoices(fields) as field (field.name)}
                        <label class="connection-rule">
                          <span>{field.label ?? field.name}</span>
                          <select aria-label={`Connection rule for ${field.label ?? field.name}`}
                            value={connectionRules[field.name] ?? ''}
                            onchange={(event) => chooseConnection(field.name, event.currentTarget.value)}>
                            <option value="">No connection</option>
                            {#if field.connection}<option value="RELATION">{connectionRuleLabels.RELATION}</option>{/if}
                            {#if field.sharedValueConnection}<option value="SHARED_VALUE">{connectionRuleLabels.SHARED_VALUE}</option>{/if}
                          </select>
                        </label>
                      {/each}
                    </div>
                  {:else}
                    <div class="fields">
                      <FieldPicker {type} initialFields={storedFields} label="Answer"
                        selected={responseSelection} onToggle={toggleAnswer}
                        canSelect={(_, path) => !hidden(path)} canExpand={(_, path) => !hidden(path)} />
                    </div>
                    <label class="inline"><input type="checkbox" bind:checked={hideAnswerLinks} /> Hide links to instances</label>
                  {/if}
                </section>
              </div>
              {#if connectionMode && group}
                <p class="hint">A group limits the starting and ending cards. Connections may pass through other loaded instances of the class.</p>
              {/if}
            {/key}
          {/if}
        {/if}
        <EditorCredentials bind:user bind:password />
        <button class="primary" disabled={!ready}>
          {saving ? 'Checking and saving…' : 'Check and save quiz'}
        </button>
      </fieldset>
    </form>
  {/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
  {#if saved}
    <p role="status">Saved “{saved.quiz.name}” with {saved.count} playable {saved.count === 1 ? 'item' : 'items'}.
      <a href="/play">Play quizzes</a>
    </p>
  {/if}
</main>

<style>
  main { width: min(100% - 32px, 910px); margin: 24px auto; }
  h1 { margin: 14px 0; font-size: 1.45rem; }
  h2 { margin: 0 0 6px; font-size: 0.9rem; }
  fieldset { display: grid; gap: 14px; margin: 0; padding: 16px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--panel); min-width: 0; }
  label { display: grid; gap: 4px; color: var(--muted); min-width: 0; }
  label.inline { display: flex; align-items: center; gap: 6px; margin-top: 6px; }
  label.connection-rule { grid-template-columns: minmax(0, 1fr) minmax(8rem, 1fr); align-items: center; gap: 8px; padding: 3px 0; }
  label.connection-rule span { overflow-wrap: anywhere; }
  input:not([type='checkbox']), select { width: 100%; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .row, .field-panels { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); gap: 12px; }
  .field-panels section { min-width: 0; }
  .fields, .group-tree { max-height: 280px; overflow-y: auto; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .field-tabs { display: flex; gap: 8px; margin-bottom: 6px; }
  .field-tabs button { font-size: 0.9rem; padding: 0 4px; color: var(--muted); border-bottom: 2px solid transparent; }
  .field-tabs button[aria-pressed='true'] { color: var(--fg); border-color: var(--accent); font-weight: 650; }
  .primary { justify-self: start; padding: 9px 16px; border-radius: var(--radius-sm); background: var(--accent); color: white; font-weight: 600; }
  .primary:disabled { opacity: 0.55; }
  .hint { margin: 0; color: var(--muted); }
  .sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .error { color: #b00020; }
</style>
