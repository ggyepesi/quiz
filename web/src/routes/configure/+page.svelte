<script>
  import { onMount } from 'svelte';
  import { basicCred, getDimensions, getFields, getGroups, getQuizSetup, saveQuiz, typeLabel } from '$lib/api.js';
  import FieldPicker from '$lib/FieldPicker.svelte';
  import GroupTree from '$lib/GroupTree.svelte';
  import { isTextualKind } from '$lib/fieldKinds.js';
  import { usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let domains = $state([]);
  let formats = $state([]);
  let domain = $state('');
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
  let connectionFields = $state([]);
  let hintField = $state('');
  let user = $state('builder');
  let password = $state('');
  let loading = $state(true);
  let loadingClass = $state(false);
  let saving = $state(false);
  let error = $state('');
  let saved = $state(null);
  let classRequest = 0;

  const types = $derived(domains.find((entry) => entry.name === domain)?.types ?? []);
  const format = $derived(formats.find((entry) => entry.mode === mode));
  const connectionMode = $derived(usesConnectionFields(mode));

  onMount(async () => {
    try {
      const setup = await getQuizSetup();
      domains = setup.domains;
      formats = setup.formats;
      if (formats.length) selectMode(formats[0].mode);
      if (domains.length) await selectDomain(domains[0].name);
    } catch (failure) {
      error = failure.message;
    } finally {
      loading = false;
    }
  });

  function selectDomain(next) {
    domain = next;
    return selectClass(domains.find((entry) => entry.name === next)?.types[0] ?? '');
  }

  function selectMode(next) {
    mode = next;
    size = formats.find((entry) => entry.mode === next)?.defaultSize;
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
    connectionFields = [];
    hintField = '';
    error = '';
    if (!type) return;
    loadingClass = true;
    try {
      const [available, groups, facets] = await Promise.all([
        getFields(next), getGroups(next), getDimensions(next)
      ]);
      if (current !== classRequest) return;
      if (!available) throw new Error('Could not read the fields for this class.');
      fields = available;
      groupTree = groups;
      dimensions = facets ?? [];
      const query = fields.find((field) => ['image', 'images'].includes(field.kind)) ?? fields[0];
      const other = fields.filter((field) => field !== query);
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

  function excludedPaths(value) {
    const path = value.split('/');
    const labelToPath = new Map(dimensions.map((dimension) => [dimension.label, dimension.path]));
    const paths = new Set();
    for (let index = 1; index < path.length; index += 2) {
      if (labelToPath.has(path[index])) paths.add(labelToPath.get(path[index]));
    }
    return paths;
  }
  const excluded = $derived(excludedPaths(group));

  function selectGroup(next) {
    group = next === groupTree?.fullName ? '' : next;
    const skip = excludedPaths(group);
    promptFields = promptFields.filter((path) => !skip.has(path));
    answerFields = answerFields.filter((path) => !skip.has(path));
    if (!connectionMode && skip.has(hintField)) hintField = '';
  }

  function clearUsedHint() {
    if (!hintField) return;
    const used = usesConnectionFields(mode) ? [...cardFields, ...connectionFields] : [...promptFields, ...answerFields];
    if (used.some((path) => path === hintField || path.startsWith(`${hintField}.`) || hintField.startsWith(`${path}.`))) {
      hintField = '';
    }
  }

  function selectField(selection, path, checked) {
    return checked ? [...new Set([...selection, path])] : selection.filter((value) => value !== path);
  }

  function toggleQuery(path, checked) {
    if (connectionMode) {
      cardFields = selectField(cardFields, path, checked);
    } else {
      promptFields = selectField(promptFields, path, checked);
      if (checked) answerFields = selectField(answerFields, path, false);
    }
    clearUsedHint();
  }

  function toggleAnswer(path, checked) {
    if (connectionMode) {
      connectionFields = selectField(connectionFields, path, checked);
      if (checked) cardFields = cardFields.filter((field) => field !== path && !field.startsWith(`${path}.`));
    } else {
      answerFields = selectField(answerFields, path, checked);
      if (checked) promptFields = selectField(promptFields, path, false);
    }
    clearUsedHint();
  }

  async function save(event) {
    event.preventDefault();
    if (saving) return;
    saving = true;
    error = '';
    saved = null;
    try {
      saved = await saveQuiz({
        domain, quiz: { name, className: typeLabel(type), mode, group, size,
          ...(hintField ? { hintField } : {}),
          ...(connectionMode ? { queryFields: cardFields, connectionFields } : { queryFields: promptFields, answerFields }) }
      }, basicCred(user, password));
    } catch (failure) {
      error = failure.message;
    } finally {
      saving = false;
    }
  }
</script>

<main>
  <nav><a href="/">Browse</a><a href="/play">Play</a></nav>
  <h1>Configure quiz</h1>
  {#if loading}
    <p role="status">Loading quiz classes…</p>
  {:else if !domains.length && !error}
    <p>No saved domains have quiz classes.</p>
  {:else if domains.length}
    <form onsubmit={save}>
      <fieldset disabled={saving}>
        <label>Quiz name <input required maxlength="120" bind:value={name} /></label>
        <div class="row">
          <label>Domain
            <select value={domain} onchange={(event) => selectDomain(event.currentTarget.value)}>
              {#each domains as entry}<option value={entry.name}>{entry.name}</option>{/each}
            </select>
          </label>
          <label>Class
            <select value={type} onchange={(event) => selectClass(event.currentTarget.value)}>
              {#each types as address}<option value={address}>{typeLabel(address)}</option>{/each}
            </select>
          </label>
        </div>
        <div class="row">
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
                <GroupTree node={groupTree} selected={group || groupTree.fullName} onSelect={selectGroup} />
              </div>
            </section>
          {/if}
          {#if fields.length}
            <section aria-label="Quiz fields">
              {#if connectionMode}
                <p class="hint">A group limits the starting and ending cards. Connections may pass through other loaded instances of the class.</p>
              {/if}
              <div class="fields">
                {#key type}
                  <FieldPicker {type} initialFields={fields} {connectionMode}
                    promptFields={connectionMode ? cardFields : promptFields}
                    answerFields={connectionMode ? connectionFields : answerFields}
                    {hintField} onHint={(field) => hintField = field}
                    exclude={connectionMode ? undefined : excluded} onPrompt={toggleQuery} onAnswer={toggleAnswer} />
                {/key}
              </div>
            </section>
          {/if}
        {/if}
        <div class="row">
          <label>Editor username <input required autocomplete="username" bind:value={user} /></label>
          <label>Editor password <input type="password" required autocomplete="current-password" bind:value={password} /></label>
        </div>
        <button class="primary" disabled={loadingClass || (connectionMode
          ? !cardFields.length || !connectionFields.length : !promptFields.length || !answerFields.length)}>
          {saving ? 'Checking and saving…' : 'Check and save quiz'}
        </button>
      </fieldset>
    </form>
  {/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
  {#if saved}
    <p role="status">Saved “{saved.quiz.name}” with {saved.count} playable {saved.count === 1 ? 'item' : 'items'}.
      <a href="/play">Play saved quizzes</a>
    </p>
  {/if}
</main>

<style>
  main { width: min(100% - 32px, 620px); margin: 24px auto; }
  nav { display: flex; gap: 18px; }
  h1 { margin: 14px 0; font-size: 1.45rem; }
  h2 { margin: 0 0 6px; font-size: 0.9rem; }
  fieldset { display: grid; gap: 14px; margin: 0; padding: 16px; border: 1px solid var(--line); border-radius: var(--radius); background: var(--panel); min-width: 0; }
  label { display: grid; gap: 4px; color: var(--muted); min-width: 0; }
  input, select { width: 100%; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .row { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 10px; }
  .fields, .group-tree { max-height: 260px; overflow-y: auto; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .primary { justify-self: start; padding: 9px 16px; border-radius: var(--radius-sm); background: var(--accent); color: white; font-weight: 600; }
  .primary:disabled { opacity: 0.55; }
  .hint { margin: 0 0 8px; color: var(--muted); }
  .error { color: #b00020; }
</style>
