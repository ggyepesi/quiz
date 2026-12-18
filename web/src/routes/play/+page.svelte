<script>
  import { onMount } from 'svelte';
  import { basicCred, deleteSavedQuiz, getFields, getQuizSetup, getSavedQuizzes, nextSavedQuizNode, playSavedQuiz } from '$lib/api.js';
  import { alphabeticalDomains } from '$lib/domainClassSelection.js';
  import MultipleChoicePlayer from '$lib/quiz/MultipleChoicePlayer.svelte';
  import PairingPlayer from '$lib/quiz/PairingPlayer.svelte';
  import ConnectionPlayer from '$lib/quiz/ConnectionPlayer.svelte';
  import EditorCredentials from '$lib/quiz/EditorCredentials.svelte';
  import { connectionFieldChoices, connectionRuleLabels, isConnectivity, usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let catalogue = $state([]);
  let formats = $state([]);
  let game = $state(null);
  let current = $state(null);
  let loading = $state(true);
  let error = $state('');
  let deleteDialog = $state();
  let deletion = $state(null);
  let user = $state('builder');
  let password = $state('');
  let deleting = $state(false);
  let deleteError = $state('');
  let notice = $state('');

  const grouped = $derived(alphabeticalDomains(catalogue, (entry) => entry.domain).map(({ domain, quizzes }) => ({ domain,
    formats: formats.map(({ mode, label }) => ({ mode, label,
      quizzes: quizzes.filter((quiz) => quiz.mode === mode)
    })).filter((format) => format.quizzes.length)
  })));

  onMount(async () => {
    try {
      const [saved, setup] = await Promise.all([getSavedQuizzes(), getQuizSetup()]);
      catalogue = saved;
      formats = setup.formats;
    } catch (failure) {
      error = failure.message;
    } finally {
      loading = false;
    }
  });

  async function start(domain, quiz) {
    loading = true;
    error = '';
    notice = '';
    game = null;
    try {
      const [played, fields] = await Promise.all([playSavedQuiz(domain, quiz.name), usesConnectionFields(quiz.mode)
        ? getFields(`${domain}:${quiz.className}`).catch(() => []) : []]);
      const labels = new Map(connectionFieldChoices(fields).map((field) => [field.name, field.label]));
      const connections = [
        ...(quiz.connectionFields ?? []).map((field) => ({ field, mode: connectionRuleLabels.RELATION })),
        ...(quiz.sharedValueFields ?? []).map((field) => ({ field, mode: connectionRuleLabels.SHARED_VALUE }))
      ].map(({ field, mode }) => ({ label: labels.get(field) ?? field, mode }));
      current = { domain, quiz, connections };
      game = played;
    } catch (failure) {
      error = failure.message;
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
  {#if game}<button class="quit" onclick={leave}>Quit quiz</button>{/if}

  {#if loading}
    <p role="status">Loading quizzes…</p>
  {:else if game}
    <h1>{current.quiz.name}</h1>
    {#if current.connections.length}
      <section class="connections" aria-label="Connection fields">
        <h2>Connection fields</h2>
        <dl>
          {#each current.connections as connection}
            <div><dt>{connection.label}</dt><dd>{connection.mode}</dd></div>
          {/each}
        </dl>
      </section>
    {/if}
    {#key game}
      {#if current.quiz.mode === 'PAIRS'}
        <PairingPlayer {game} {replay} {leave} />
      {:else if usesConnectionFields(current.quiz.mode)}
        <ConnectionPlayer {game} {replay} {leave} yesNo={isConnectivity(current.quiz.mode)}
          nextNode={(path, endNode, guess) => nextSavedQuizNode(current.domain, current.quiz.name, path, endNode, guess)} />
      {:else}
        <MultipleChoicePlayer {game} {replay} {leave} mode={current.quiz.mode} />
      {/if}
    {/key}
  {:else}
    <h1>Play a quiz</h1>
    {#if error}<p class="error" role="alert">{error}</p>{/if}
    {#if notice}<p role="status">{notice}</p>{/if}
    {#if !catalogue.length && !error}
      <p>No saved quizzes yet. Open <a href="/configure">Configure quiz</a> to add one.</p>
    {/if}
    {#each grouped as entry (entry.domain)}
      <section aria-label={entry.domain}>
        <h2>{entry.domain}</h2>
        {#each entry.formats as format (format.mode)}
          <section class="format" aria-label={format.label}>
            <h3>{format.label}</h3>
            <ul>
              {#each format.quizzes as quiz (quiz.name)}
                <li>
                  <button class="play" onclick={() => start(entry.domain, quiz)}>
                    <strong>{quiz.name}</strong>
                    <span>{quiz.className}</span>
                  </button>
                  <button class="delete" aria-label={`Delete ${quiz.name}`} onclick={() => confirmDelete(entry.domain, quiz)}>Delete</button>
                </li>
              {/each}
            </ul>
          </section>
        {/each}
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
  .quit { justify-self: start; color: var(--accent); padding: 6px 10px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  h1 { margin: 18px 0 8px; font-size: 1.45rem; }
  h2 { margin: 14px 0 8px; font-size: 1.06rem; }
  h3 { margin: 8px 0 4px; font-size: 0.94rem; }
  section { width: 100%; min-width: 0; }
  .format { padding-inline-start: 12px; border-inline-start: 1px solid var(--line-strong); }
  ul { padding: 0; margin: 0; list-style: none; display: grid; gap: 6px; }
  li { display: flex; align-items: center; border: 1px solid var(--line); border-radius: var(--radius-sm); background: var(--panel); }
  .play { flex: 1; min-width: 0; text-align: left; padding: 10px 12px; display: grid; gap: 2px; overflow-wrap: anywhere; }
  .play:hover { color: var(--accent); }
  .delete { color: #b00020; padding: 8px 10px; }
  .delete:hover { text-decoration: underline; }
  li span { color: var(--muted); }
  .connections { width: auto; max-width: 100%; }
  .connections h2 { margin: 4px 0; font-size: 0.9rem; }
  dl { display: flex; flex-wrap: wrap; gap: 6px 16px; margin: 0; }
  dl div { display: flex; align-items: baseline; flex-wrap: wrap; gap: 2px 6px; }
  dd { margin: 0; color: var(--muted); }
  dialog { width: min(100% - 32px, 460px); padding: 20px; color: var(--fg); border: 1px solid var(--line-strong); border-radius: var(--radius); }
  dialog::backdrop { background: rgb(16 24 40 / 45%); }
  dialog h2 { margin-top: 0; overflow-wrap: anywhere; }
  fieldset { display: grid; gap: 12px; padding: 0; margin: 0; border: 0; min-width: 0; }
  .dialog-actions { display: flex; justify-content: flex-end; gap: 8px; }
  .dialog-actions button { padding: 8px 12px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .error { color: #b00020; }
</style>
