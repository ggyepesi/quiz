<script>
  import { onMount } from 'svelte';
  import { getSavedQuizzes, nextSavedQuizNode, playSavedQuiz } from '$lib/api.js';
  import MultipleChoicePlayer from '$lib/quiz/MultipleChoicePlayer.svelte';
  import PairingPlayer from '$lib/quiz/PairingPlayer.svelte';
  import ConnectionPlayer from '$lib/quiz/ConnectionPlayer.svelte';
  import { isConnectivity, usesConnectionFields } from '$lib/quiz/connectionModes.js';

  let catalogue = $state([]);
  let game = $state(null);
  let current = $state(null);
  let loading = $state(true);
  let error = $state('');

  onMount(async () => {
    try {
      catalogue = await getSavedQuizzes();
    } catch (failure) {
      error = failure.message;
    } finally {
      loading = false;
    }
  });

  async function start(domain, quiz) {
    loading = true;
    error = '';
    game = null;
    try {
      game = await playSavedQuiz(domain, quiz.name);
      current = { domain, quiz };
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
</script>

<main>
  {#if game}<button class="text-button back-to-list" onclick={leave}>All saved quizzes</button>{/if}

  {#if loading}
    <p role="status">Loading quizzes…</p>
  {:else if game}
    <h1>{current.quiz.name}</h1>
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
    {#if !catalogue.length && !error}
      <p>No saved quizzes yet. Open <a href="/configure">Configure quiz</a> to add one.</p>
    {/if}
    {#each catalogue as entry (entry.domain)}
      <section>
        <h2>{entry.domain}</h2>
        <ul>
          {#each entry.quizzes as quiz (quiz.name)}
            <li>
              <button onclick={() => start(entry.domain, quiz)}>
                <strong>{quiz.name}</strong>
                <span>{quiz.className}</span>
              </button>
            </li>
          {/each}
        </ul>
      </section>
    {/each}
  {/if}
</main>

<style>
  main { width: min(100% - 32px, 660px); margin: 24px auto; display: grid; justify-items: center; }
  .back-to-list { justify-self: start; }
  h1 { margin: 18px 0 8px; font-size: 1.45rem; }
  h2 { margin: 14px 0 8px; font-size: 1.06rem; }
  section, ul { width: 100%; }
  ul { padding: 0; margin: 0; list-style: none; display: grid; gap: 6px; }
  li button { width: 100%; text-align: left; padding: 12px; border: 1px solid var(--line); background: var(--panel); border-radius: var(--radius-sm); display: grid; gap: 2px; }
  li button:hover { border-color: var(--accent); }
  li span { color: var(--muted); }
  .text-button { color: var(--accent); padding: 0; }
  .error { color: #b00020; }
</style>
