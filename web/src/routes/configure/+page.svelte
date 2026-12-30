<script>
  import { onMount, tick } from 'svelte';
  import { basicCred, getDimensions, getFields, getGroups, getQuizSetup, getSavedQuizzes,
    nextTrialQuizNode, saveQuiz, tryQuiz, typeLabel } from '$lib/api.js';
  import DomainClassPicker from '$lib/DomainClassPicker.svelte';
  import FieldPicker from '$lib/FieldPicker.svelte';
  import GroupTree from '$lib/GroupTree.svelte';
  import EditorCredentials from '$lib/quiz/EditorCredentials.svelte';
  import QuizPlayer from '$lib/quiz/QuizPlayer.svelte';
  import QuizProblem from '$lib/quiz/QuizProblem.svelte';
  import MapAppearance from '$lib/maps/MapAppearance.svelte';
  import { preferredClass } from '$lib/domainClassSelection.js';
  import { isTextualKind } from '$lib/fieldKinds.js';
  import { connectionFieldChoices, connectionRuleLabels, usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let domains = $state([]);
  let formats = $state([]);
  let connectionMoveModes = $state([]);
  let catalogue = $state([]);
  let original = $state(null);
  let type = $state('');
  let name = $state('');
  let description = $state('');
  let mode = $state('');
  let moveMode = $state('FREE');
  let size = $state();
  let fields = $state([]);
  let groupTree = $state(null);
  let group = $state('');
  let rankingField = $state('');
  let topN = $state();
  let dimensions = $state([]);
  let promptFields = $state([]);
  let promptLimits = $state({});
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
  let startingTrial = $state(false);
  let error = $state('');
  let retry = $state(null);
  let saved = $state(null);
  let trial = $state(null);
  let trialDialog = $state();
  let trialResult = $state('');
  let classRequest = 0;

  const domainOf = (address) => domains.find((entry) => entry.types.includes(address))?.name;
  const domain = $derived(domainOf(type));
  const savedForDomain = $derived(catalogue.find((entry) => entry.domain === domain)?.quizzes ?? []);
  const format = $derived(formats.find((entry) => entry.mode === mode));
  const connectionMode = $derived(usesConnectionFields(mode));
  const categorize = $derived(mode === 'CATEGORIZE');
  const supportsMaps = $derived(mode === 'ABCD' || mode === 'LIST');
  const storedFields = $derived(fields.filter((field) => !field.mapOptions));
  const rankingFields = $derived(fields.filter((field) => field.canRank));
  const mapClue = $derived(supportsMaps
    ? fields.find((field) => field.mapOptions && promptFields.includes(field.name))?.mapOptions : null);
  const currentGroup = $derived(group ? findNode(groupTree, group) : groupTree);
  const querySelection = $derived(connectionMode ? cardFields
    : promptFields.filter((path) => !hidden(path) && (supportsMaps || !fields.find((field) => field.name === path)?.mapOptions)));
  const connectionFields = $derived(Object.keys(connectionRules));
  const responseSelection = $derived(connectionMode ? connectionFields : answerFields.filter((path) => !hidden(path)));
  const ready = $derived(!loadingClass && querySelection.length > 0 &&
    (!rankingField || (Number.isInteger(topN) && topN > 0 && topN <= 2147483647)) &&
    (categorize ? currentGroup?.canCategorize : responseSelection.length > 0));

  onMount(loadSetup);

  function clearError() {
    error = '';
    retry = null;
  }

  function showError(failure, action) {
    error = failure.message;
    retry = !failure.status || failure.status >= 500 ? action : null;
  }

  async function loadSetup() {
    loading = true;
    clearError();
    try {
      const setup = await getQuizSetup();
      domains = setup.domains;
      formats = setup.formats;
      connectionMoveModes = setup.sixDegreesMoveModes ?? [];
      if (formats.length) selectMode(formats[0].mode);
      const requested = new URL(window.location.href).searchParams;
      if (requested.has('quiz')) {
        await loadCatalogue();
        await openSavedQuiz(requested.get('domain'), requested.get('quiz'));
      } else {
        await Promise.all([selectClass(preferredClass(domains)), loadCatalogue()]);
      }
    } catch (failure) {
      showError(failure, loadSetup);
    } finally {
      loading = false;
    }
  }

  /** Open a saved quiz chosen elsewhere (Modify in Play) exactly as the Saved quiz menu does. */
  async function openSavedQuiz(quizDomain, title) {
    const quiz = catalogue.find((entry) => entry.domain === quizDomain)?.quizzes.find((entry) => entry.name === title);
    const address = quiz && `${quizDomain}:${quiz.className}`;
    if (!quiz || domainOf(address) !== quizDomain) {
      await selectClass(preferredClass(domains));
      showError({ message: `The saved quiz “${title}” is not available in ${quizDomain}.`, status: 404 });
      return;
    }
    type = address;
    await selectSavedQuiz(title);
  }

  async function loadCatalogue() {
    try {
      catalogue = await getSavedQuizzes();
    } catch (failure) {
      showError(failure, loadCatalogue);
    }
  }

  function chooseClass(next) {
    if (original && domainOf(next) !== domain) {
      original = null;
      name = '';
      description = '';
      moveMode = 'FREE';
    }
    return selectClass(next);
  }

  function selectMode(next) {
    mode = next;
    size = formats.find((entry) => entry.mode === next)?.defaultSize;
    if (next !== 'CATEGORIZE' && findNode(groupTree, group)?.role === 'FACET') group = '';
    clearUsedHint();
  }

  async function selectClass(next, retrySelection = () => selectClass(next)) {
    const current = ++classRequest;
    type = next;
    groupTree = null;
    group = '';
    rankingField = '';
    topN = undefined;
    dimensions = [];
    fields = [];
    promptFields = [];
    promptLimits = {};
    answerFields = [];
    cardFields = [];
    connectionRules = {};
    hintField = '';
    mapExtent = '';
    mapAppearance = { background: 'plain', placeNames: false };
    answerTab = 'answers';
    hideQueryLinks = false;
    hideAnswerLinks = false;
    trialResult = '';
    clearError();
    saved = null;
    loadingClass = !!next;
    if (!next) return false;
    try {
      const [available, groups, facets] = await Promise.all([
        getFields(next), getGroups(next), getDimensions(next)
      ]);
      if (current !== classRequest) return false;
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
      return true;
    } catch (failure) {
      if (current === classRequest) showError(failure, retrySelection);
      return false;
    } finally {
      if (current === classRequest) loadingClass = false;
    }
  }

  async function selectSavedQuiz(title) {
    const quiz = savedForDomain.find((entry) => entry.name === title);
    if (!quiz) {
      original = null;
      name = '';
      description = '';
      moveMode = 'FREE';
      if (formats.length) selectMode(formats[0].mode);
      await selectClass(type);
      return;
    }
    const address = `${domain}:${quiz.className}`;
    original = quiz;
    name = quiz.name;
    description = quiz.description ?? '';
    if (domainOf(address) !== domain) {
      showError({ message: `The saved class “${quiz.className}” is unavailable. Choose a class to update this quiz.`, status: 400 });
      return;
    }
    const loaded = await selectClass(address, () => selectSavedQuiz(title));
    if (!loaded || original?.name !== quiz.name || type !== address) return;
    mode = quiz.mode;
    moveMode = quiz.moveMode ?? 'FREE';
    size = quiz.size;
    group = quiz.group ?? '';
    rankingField = quiz.topN?.field ?? '';
    topN = quiz.topN?.limit;
    promptFields = connectionMode ? [] : innermost(quiz.queryFields ?? []);
    promptLimits = { ...(quiz.promptLimits ?? {}) };
    cardFields = connectionMode ? innermost(quiz.queryFields ?? []) : [];
    answerFields = innermost(quiz.answerFields ?? []);
    connectionRules = Object.fromEntries([
      ...(quiz.connectionFields ?? []).map(field => [field, 'RELATION']),
      ...(quiz.sharedValueFields ?? []).map(field => [field, 'SHARED_VALUE'])
    ]);
    hintField = quiz.hintField ?? '';
    hideQueryLinks = quiz.hideQueryLinks ?? false;
    hideAnswerLinks = quiz.hideAnswerLinks ?? false;
    if (quiz.mapClue && mapClue) {
      mapExtent = quiz.mapClue.extent ?? mapClue.defaultExtent;
      mapAppearance = {
        background: quiz.mapClue.background ?? mapClue.defaultAppearance.background,
        placeNames: quiz.mapClue.placeNames ?? mapClue.defaultAppearance.placeNames
      };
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

  // As in QuizApp, an owner reads as ticked while a field inside it is selected, and only the
  // innermost selections are kept: ticking an owner with nothing inside selects its caption,
  // ticking a nested field replaces any ticked owner above it, and unticking clears the branch.
  const inside = (owner, path) => path.startsWith(`${owner}.`);
  const innermost = (paths) => paths.filter((path) => !paths.some((other) => inside(path, other)));

  function selectField(selection, path, checked) {
    return checked
      ? [...new Set([...selection.filter((value) => !inside(value, path)), path])]
      : selection.filter((value) => value !== path && !inside(path, value));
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

  function setPromptLimit(path, max) {
    if (Number.isNaN(max)) delete promptLimits[path];
    else promptLimits[path] = max;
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

  function draft() {
    const quiz = {
      name, description, className: typeLabel(type), mode, group, size,
      queryFields: querySelection,
      ...(hintField ? { hintField } : {}),
      ...(rankingField ? { topN: { field: rankingField, limit: topN } } : {}),
      ...(hideQueryLinks ? { hideQueryLinks } : {}),
      ...(hideAnswerLinks && !connectionMode && !categorize ? { hideAnswerLinks } : {})
    };
    if (mapClue) {
      quiz.mapClue = { field: mapClue.field, extent: mapExtent,
        ...(mapClue.appearanceOptions?.backgrounds?.length ? { background: mapAppearance.background } : {}),
        ...(mapClue.appearanceOptions?.placeNames ? { placeNames: mapAppearance.placeNames } : {}) };
    }
    if (!connectionMode) {
      const limits = Object.fromEntries(Object.entries(promptLimits).filter(([path]) =>
        querySelection.includes(path) && !querySelection.some((field) => field.startsWith(`${path}.`))));
      if (Object.keys(limits).length) quiz.promptLimits = limits;
    }
    if (connectionMode) {
      quiz.connectionFields = connectionFields.filter((field) => connectionRules[field] === 'RELATION');
      quiz.sharedValueFields = connectionFields.filter((field) => connectionRules[field] === 'SHARED_VALUE');
      if (mode === 'SIX_DEGREES' && moveMode !== 'FREE') quiz.moveMode = moveMode;
    } else if (!categorize) {
      quiz.answerFields = responseSelection;
    }
    return { domain, quiz };
  }

  async function save(event) {
    event?.preventDefault();
    if (saving || startingTrial || !ready) return;
    saving = true;
    clearError();
    saved = null;
    trialResult = '';
    try {
      const request = draft();
      const previous = original;
      saved = await saveQuiz(previous ? { ...request, original: previous } : request, basicCred(user, password));
      const quizzes = previous
        ? savedForDomain.map(quiz => quiz.name === previous.name ? saved.quiz : quiz)
        : [...savedForDomain, saved.quiz];
      catalogue = [...catalogue.filter(entry => entry.domain !== request.domain), { domain: request.domain, quizzes }];
      if (previous) original = saved.quiz;
    } catch (failure) {
      showError(failure, save);
    } finally {
      saving = false;
    }
  }

  async function startTrial() {
    if (startingTrial || saving || !ready) return;
    startingTrial = true;
    trialResult = '';
    clearError();
    try {
      const request = draft();
      trial = { ...await tryQuiz(request), quiz: request.quiz };
      await tick();
      trialDialog.showModal();
    } catch (failure) {
      showError(failure, startTrial);
    } finally {
      startingTrial = false;
    }
  }

  function finishTrial(result) {
    trialResult = result;
    trialDialog.close();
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
      <fieldset disabled={saving || startingTrial}>
        <DomainClassPicker {domains} {type} onselect={chooseClass} />
        {#if savedForDomain.length}
          <label>Saved quiz
            <select value={original?.name ?? ''} disabled={loadingClass}
              onchange={(event) => selectSavedQuiz(event.currentTarget.value)}>
              <option value="">New quiz</option>
              {#each savedForDomain as quiz (quiz.name)}
                <option value={quiz.name}>{quiz.name}</option>
              {/each}
            </select>
          </label>
        {/if}
        <div class="row">
          <label>Quiz name <input required maxlength="120" bind:value={name} /></label>
          <label>Quiz type
            <select value={mode} onchange={(event) => selectMode(event.currentTarget.value)}>
              {#each formats as option}<option value={option.mode}>{option.label}</option>{/each}
            </select>
          </label>
          {#if mode === 'SIX_DEGREES' && connectionMoveModes.length}
            <label>Move selection
              <select bind:value={moveMode}>
                {#each connectionMoveModes as option}<option value={option.mode}>{option.label}</option>{/each}
              </select>
            </label>
          {/if}
          {#if format}
            <label>{connectionMode ? 'Rounds' : mode === 'PAIRS' ? 'Pairs' : 'Questions'}
              <input type="number" min={format.min} max={format.max} required bind:value={size} />
            </label>
          {/if}
        </div>
        <label>Description <textarea rows="2" bind:value={description}></textarea></label>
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
          {#if rankingFields.length || rankingField}
            <div class="row">
              <label>Top N by field
                <select bind:value={rankingField}>
                  <option value="">All cards</option>
                  {#if rankingField && !rankingFields.some((field) => field.name === rankingField)}
                    <option value={rankingField}>{rankingField} (unavailable)</option>
                  {/if}
                  {#each rankingFields as field (field.name)}
                    <option value={field.name}>{field.label ?? field.name}</option>
                  {/each}
                </select>
              </label>
              {#if rankingField}
                <label>Top N
                  <input type="number" min="1" max="2147483647" step="1" bind:value={topN} required />
                </label>
              {/if}
            </div>
            {#if rankingField}
              <p class="hint">Rank cards in the selected group from highest to lowest before checking clues.</p>
            {/if}
          {/if}
          {#if fields.length}
            {#key `${type}:${connectionMode}:${categorize}`}
              <div class="field-panels">
                <section aria-label={connectionMode ? 'Card fields' : 'Query fields'}>
                  <h2>{connectionMode ? 'Card fields' : 'Query fields'}</h2>
                  <div class="fields">
                    <FieldPicker {type} initialFields={fields} label={connectionMode ? 'Card' : 'Query'}
                      selected={querySelection} onToggle={toggleQuery}
                      limits={promptLimits} onLimit={connectionMode ? null : setPromptLimit}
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
        <div class="actions">
          <button type="button" class="secondary" disabled={!ready} onclick={startTrial}>
            {startingTrial ? 'Starting trial…' : 'Try quiz'}
          </button>
          <button class="primary" disabled={!ready}>
            {saving ? 'Checking and saving…' : original ? 'Check and save changes' : 'Check and save quiz'}
          </button>
        </div>
      </fieldset>
    </form>
  {/if}
  {#if error}
    <QuizProblem message={error} actions={[
      ...(retry ? [{ label: 'Retry', run: retry }] : []),
      { label: 'Edit settings', run: clearError }
    ]} />
  {/if}
  {#if trialResult}<p role="status">{trialResult}</p>{/if}
  {#if saved}
    <p role="status">Saved “{saved.quiz.name}” with {saved.count} playable {saved.count === 1 ? 'item' : 'items'}.
      <a href="/play">Play quizzes</a>
    </p>
  {/if}
</main>

<dialog bind:this={trialDialog} aria-label="Try quiz" onclose={() => { trial = null; }}>
  {#if trial}
    <QuizPlayer quiz={trial.quiz} game={trial.game} {fields}
      leave={() => trialDialog.close()} finish={finishTrial}
      nextNode={(path, endNode, guess) => nextTrialQuizNode(trial.connectionRun, path, endNode, guess)} />
  {/if}
</dialog>

<style>
  main { width: min(100% - 32px, 910px); margin: 24px auto; }
  h1 { margin: 14px 0; font-size: 1.45rem; }
  h2 { margin: 0 0 6px; font-size: 0.9rem; }
  fieldset { display: grid; gap: 14px; margin: 0; padding: 16px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--panel); min-width: 0; }
  label { display: grid; gap: 4px; color: var(--muted); min-width: 0; }
  label.inline { display: flex; align-items: center; gap: 6px; margin-top: 6px; }
  label.connection-rule { grid-template-columns: minmax(0, 1fr) minmax(8rem, 1fr); align-items: center; gap: 8px; padding: 3px 0; }
  label.connection-rule span { overflow-wrap: anywhere; }
  input:not([type='checkbox']), select, textarea { width: 100%; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .row, .field-panels { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); gap: 12px; }
  .field-panels section { min-width: 0; }
  .fields, .group-tree { max-height: 280px; overflow-y: auto; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .field-tabs { display: flex; gap: 8px; margin-bottom: 6px; }
  .field-tabs button { font-size: 0.9rem; padding: 0 4px; color: var(--muted); border-bottom: 2px solid transparent; }
  .field-tabs button[aria-pressed='true'] { color: var(--fg); border-color: var(--accent); font-weight: 650; }
  .primary { justify-self: start; padding: 9px 16px; border-radius: var(--radius-sm); background: var(--accent); color: white; font-weight: 600; }
  .secondary { padding: 9px 16px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .actions { display: flex; flex-wrap: wrap; gap: 8px; }
  .actions button:disabled { opacity: 0.55; }
  .hint { margin: 0; color: var(--muted); }
  .sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  dialog { width: min(100% - 24px, 760px); max-height: 90dvh; overflow: auto; padding: 16px;
    border: 1px solid var(--line-strong); border-radius: var(--radius); background: var(--panel); color: var(--fg); }
  dialog::backdrop { background: rgb(16 24 40 / 45%); }
</style>
