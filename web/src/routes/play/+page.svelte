<script>
  import { onMount } from 'svelte';
  import { goto } from '$app/navigation';
  import { basicCred, deleteSavedQuiz, getFields, getQuizSetup, getSavedQuizzes, nextSavedQuizNode, playSavedQuiz } from '$lib/api.js';
  import { alphabeticalDomains } from '$lib/domainClassSelection.js';
  import QuizPlayer from '$lib/quiz/QuizPlayer.svelte';
  import QuizProblem from '$lib/quiz/QuizProblem.svelte';
  import EditorCredentials from '$lib/quiz/EditorCredentials.svelte';
  import { usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let catalogue = $state([]);
  let formats = $state([]);
  let game = $state(null);
  let current = $state(null);
  let loading = $state(true);
  let error = $state('');
  let failedStart = $state(null);
  let deleteDialog = $state();
  let deletion = $state(null);
  let user = $state('builder');
  let password = $state('');
  let deleting = $state(false);
  let deleteError = $state('');
  let notice = $state('');
  let openDomains = $state([]);

  const grouped = $derived(alphabeticalDomains(catalogue, (entry) => entry.domain).map(({ domain, quizzes }) => ({ domain,
    formats: formats.map(({ mode, label }) => ({ mode, label,
      quizzes: quizzes.filter((quiz) => quiz.mode === mode)
    })).filter((format) => format.quizzes.length)
  })));

  onMount(loadCatalogue);

  async function loadCatalogue() {
    loading = true;
    error = '';
    try {
      const [saved, setup] = await Promise.all([getSavedQuizzes(), getQuizSetup()]);
      catalogue = saved;
      formats = setup.formats;
    } catch (failure) {
      error = failure.message;
    } finally {
      loading = false;
    }
  }

  async function start(domain, quiz) {
    loading = true;
    error = '';
    failedStart = null;
    notice = '';
    game = null;
    try {
      const [played, fields] = await Promise.all([playSavedQuiz(domain, quiz.name), usesConnectionFields(quiz.mode)
        ? getFields(`${domain}:${quiz.className}`).catch(() => []) : []]);
      current = { domain, quiz, fields };
      game = played;
    } catch (failure) {
      error = failure.message;
      failedStart = { domain, quiz };
    } finally {
      loading = false;
    }
  }

  function leave() {
    game = null;
    current = null;
  }

  function replay() {
    return start(current.domain, current.quiz);
  }

  /** A domain starts folded; each click opens or closes only that domain. */
  function toggleDomain(domain) {
    openDomains = openDomains.includes(domain)
      ? openDomains.filter((name) => name !== domain) : [...openDomains, domain];
  }

  function modify(domain, quiz) {
    return goto(`/configure?${new URLSearchParams({ domain, quiz: quiz.name })}`);
  }

  function confirmDelete(domain, quiz) {
    deletion = { domain, quiz };
    deleteError = '';
    notice = '';
    deleteDialog.showModal();
  }

  function closeDelete() {
    deletion = null;
    password = '';
  }

  async function remove(event) {
    event.preventDefault();
    if (deleting || !deletion) return;
    const { domain, quiz } = deletion;
    deleting = true;
    deleteError = '';
    try {
      await deleteSavedQuiz(domain, quiz.name, basicCred(user, password));
      catalogue = catalogue.map((entry) => entry.domain === domain
        ? { domain, quizzes: entry.quizzes.filter((saved) => saved.name !== quiz.name) }
        : entry).filter((entry) => entry.quizzes.length);
      notice = `Deleted “${quiz.name}” from ${domain}.`;
      deleteDialog.close();
    } catch (failure) {
      deleteError = failure.message;
    } finally {
      deleting = false;
    }
  }
</script>

<main>
  {#if loading}
    <p role="status">Loading quizzes…</p>
  {:else if game}
    <QuizPlayer quiz={current.quiz} fields={current.fields} {game} {replay} {leave}
      nextNode={(path, endNode, guess) => nextSavedQuizNode(current.domain, current.quiz.name, path, endNode, guess)} />
  {:else}
    <h1>Play a quiz</h1>
    {#if error}
      <QuizProblem message={error} actions={failedStart ? [
        { label: 'Retry', run: () => start(failedStart.domain, failedStart.quiz) },
        { label: 'Choose another quiz', run: () => { error = ''; failedStart = null; } }
      ] : [{ label: 'Retry', run: loadCatalogue }]} />
    {/if}
    {#if notice}<p role="status">{notice}</p>{/if}
    {#if !catalogue.length && !error}
      <p>No saved quizzes yet. Open <a href="/configure">Configure quiz</a> to add one.</p>
    {/if}
    {#each grouped as entry (entry.domain)}
      {@const open = openDomains.includes(entry.domain)}
      <section aria-label={entry.domain}>
        <h2>
          <button class="domain" aria-expanded={open} onclick={() => toggleDomain(entry.domain)}>
            <span class="glyph" aria-hidden="true">{open ? '▾' : '▸'}</span>
            {entry.domain} <span class="count">({entry.formats.reduce((sum, format) => sum + format.quizzes.length, 0)})</span>
          </button>
        </h2>
        {#if open}
        {#each entry.formats as format (format.mode)}
          <section class="format" aria-label={format.label}>
            <h3>{format.label}</h3>
            <ul>
              {#each format.quizzes as quiz (quiz.name)}
                <li>
                  <div class="details">
                    <strong>{quiz.name}</strong>
                    <span>{quiz.className}</span>
                    {#if quiz.description}<span class="description">{quiz.description}</span>{/if}
                  </div>
                  <div class="actions">
                    <button class="action" aria-label={`Play ${quiz.name}`} onclick={() => start(entry.domain, quiz)}>Play</button>
                    <button class="action" aria-label={`Modify ${quiz.name}`} onclick={() => modify(entry.domain, quiz)}>Modify</button>
                    <button class="action delete" aria-label={`Delete ${quiz.name}`} onclick={() => confirmDelete(entry.domain, quiz)}>Delete</button>
                  </div>
                </li>
              {/each}
            </ul>
          </section>
        {/each}
        {/if}
      </section>
    {/each}
  {/if}
</main>

<dialog bind:this={deleteDialog} aria-labelledby="delete-quiz-title" onclose={closeDelete}
  oncancel={(event) => { if (deleting) event.preventDefault(); }}>
  {#if deletion}
    <h2 id="delete-quiz-title">Delete “{deletion.quiz.name}”?</h2>
    <p>This will remove the saved quiz from {deletion.domain}.</p>
    <form onsubmit={remove}>
      <fieldset disabled={deleting}>
        <EditorCredentials bind:user bind:password />
        {#if deleteError}<p class="error" role="alert">{deleteError}</p>{/if}
        <div class="dialog-actions">
          <button type="button" onclick={() => deleteDialog.close()}>Cancel</button>
          <button class="delete">{deleting ? 'Deleting…' : 'Delete quiz'}</button>
        </div>
      </fieldset>
    </form>
  {/if}
</dialog>

<style>
  main { width: min(100% - 32px, 660px); margin: 24px auto; display: grid; justify-items: center; }
  h1 { margin: 18px 0 8px; font-size: 1.45rem; }
  h2 { margin: 14px 0 8px; font-size: 1.06rem; }
  h3 { margin: 8px 0 4px; font-size: 0.94rem; }
  section { width: 100%; min-width: 0; }
  .domain { display: flex; align-items: baseline; gap: 6px; padding: 4px 0; font: inherit; text-align: left; }
  .domain:hover { color: var(--accent); }
  .glyph { width: 1em; color: var(--muted); }
  .count { color: var(--muted); font-weight: normal; }
  .format { padding-inline-start: 12px; border-inline-start: 1px solid var(--line-strong); }
  ul { padding: 0; margin: 0; list-style: none; display: grid; gap: 6px; }
  li { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding: 10px 12px; border: 1px solid var(--line); border-radius: var(--radius-sm); background: var(--panel); }
  .details { flex: 1; min-width: 12rem; display: grid; gap: 2px; overflow-wrap: anywhere; }
  .actions { display: flex; gap: 6px; }
  .action { padding: 6px 10px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .action:hover { color: var(--accent); }
  .delete { color: #b00020; }
  .delete:hover { color: #b00020; text-decoration: underline; }
  li span { color: var(--muted); }
  .description { white-space: pre-wrap; }
  dialog { width: min(100% - 32px, 460px); padding: 20px; color: var(--fg); border: 1px solid var(--line-strong); border-radius: var(--radius); }
  dialog::backdrop { background: rgb(16 24 40 / 45%); }
  dialog h2 { margin-top: 0; overflow-wrap: anywhere; }
  fieldset { display: grid; gap: 12px; padding: 0; margin: 0; border: 0; min-width: 0; }
  .dialog-actions { display: flex; justify-content: flex-end; gap: 8px; }
  .dialog-actions button { padding: 8px 12px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .error { color: #b00020; }
</style>
