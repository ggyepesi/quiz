<script>
  import QuizPrompt from './QuizPrompt.svelte';
  import RoundActions from './RoundActions.svelte';
  import QuizHint from './QuizHint.svelte';
  import QuizPromptProblem from './QuizPromptProblem.svelte';
  import { promptRecovery } from './promptRecovery.svelte.js';

  let { game, replay, leave, yesNo, nextNode, finish = null } = $props();
  let index = $state(0);
  let path = $state([]);
  let answer = $state(null);
  let shown = $state(false);
  let hintShown = $state(false);
  let guessText = $state('');
  let feedback = $state('');
  let checking = $state(false);
  let skipped = $state(0);
  const recovery = promptRecovery();

  const round = $derived(game.rounds[index]);
  const canGuess = $derived(!yesNo && !!game.nodeChoices?.length);
  const complete = $derived(shown || (canGuess
    ? path.at(-1)?.toNode === round?.endNode
    : path.length === round?.steps.length));
  const connected = $derived((round?.steps.length ?? 0) > 0);
  const answered = $derived(shown || answer !== null);

  function showAnswer() {
    shown = true;
    path = round.steps;
    feedback = yesNo ? '' : 'Shortest path shown.';
  }

  function choose(choice) {
    answer = choice;
    path = round.steps;
  }

  async function extend(guess) {
    if (checking || complete || recovery.current) return;
    const activeRound = index;
    checking = true;
    feedback = '';
    try {
      const { step } = await nextNode([round.startNode, ...path.map((step) => step.toNode)], round.endNode, guess);
      if (activeRound !== index) return;
      if (!step) {
        feedback = 'Dead end. Undo a step to try another route.';
        return;
      }
      path = [...path, step];
      guessText = '';
      feedback = step.toNode === round.endNode ? 'Path complete.' : guess ? '' : 'Next node revealed.';
    } catch (failure) {
      if (activeRound === index) recovery.report({ message: failure.message, retry: () => extend(guess) });
    } finally {
      if (activeRound === index) checking = false;
    }
  }

  function submitGuess(event) {
    event.preventDefault();
    const choice = game.nodeChoices.find(({ label }) => label.toLowerCase() === guessText.trim().toLowerCase());
    if (choice) extend(choice.key);
    else feedback = 'Choose a card from the list.';
  }

  function revealNext() {
    if (canGuess) extend(null);
    else path = round.steps.slice(0, path.length + 1);
  }

  function undo() {
    path = path.slice(0, -1);
    guessText = '';
    feedback = 'Last step undone.';
  }

  function advance() {
    recovery.clear();
    checking = false;
    index++;
    path = [];
    answer = null;
    shown = false;
    hintShown = false;
    guessText = '';
    feedback = '';
    if (index === game.rounds.length) finish?.('Trial complete.');
  }

  function skipRound() {
    skipped++;
    advance();
  }
</script>

{#if round}
  <p class="progress">Round {index + 1} of {game.rounds.length}</p>
  <section class="game" aria-labelledby="connection-question">
    <h2 id="connection-question">{yesNo ? 'Are these two connected?' : 'How are these two connected?'}</h2>
    {#key index}
      <div class="cards" inert={!!recovery.current}>
        <div class="card">
          <QuizPrompt fields={round.start} onFailure={recovery.report} />
          {#if hintShown && round.startHint}<QuizHint field={round.startHint} />{/if}
        </div>
        <div class="card">
          <QuizPrompt fields={round.end} onFailure={recovery.report} />
          {#if hintShown && round.endHint}<QuizHint field={round.endHint} />{/if}
        </div>
      </div>
    {/key}
    <QuizPromptProblem {recovery} skip={skipRound} {leave} skipLabel="Skip round" />
    {#if skipped}<p role="status">Rounds skipped: {skipped}</p>{/if}
    {#if yesNo && answered}
      <p role="status">
        {#if answer !== null}{answer === connected ? 'Correct.' : 'Incorrect.'}{/if}
        {connected ? 'These two are connected. Here is the shortest path.' : 'There is no path between them in the loaded data.'}
      </p>
    {/if}
    {#if path.length}
      <ol aria-label={canGuess ? 'Your path' : 'Revealed path'} aria-live="polite">
        {#each path as step}
          <li>
            {#each [step, ...(step.additionalReasons ?? [])] as reason}
              {@const arrow = reason.undirected ? '—' : reason.forward ? '→' : '←'}
              <div><strong>{step.from}</strong> {arrow} {reason.relationship} {arrow} <strong>{step.to}</strong></div>
            {/each}
          </li>
        {/each}
      </ol>
    {/if}
    {#if canGuess && !complete && !recovery.current}
      <form class="next-node" onsubmit={submitGuess}>
        <label for="next-connection-node">Next node</label>
        <input id="next-connection-node" list="connection-nodes" bind:value={guessText} autocomplete="off" disabled={checking} />
        <datalist id="connection-nodes">
          {#each game.nodeChoices as choice (choice.key)}<option value={choice.label}></option>{/each}
        </datalist>
        <button disabled={checking || !guessText.trim()}>Add node</button>
      </form>
    {/if}
    {#if feedback}<p role="status">{feedback}</p>{/if}
    {#if !recovery.current}
      <RoundActions reveal={(yesNo ? answered : complete || checking) ? null : showAnswer}
        hint={!hintShown && (round.startHint || round.endHint) && !(yesNo ? answered : complete || checking) ? () => hintShown = true : null}
        advance={(!yesNo || answered) && !checking ? advance : null}
        advanceLabel={index + 1 < game.rounds.length ? 'Next round' : finish ? 'Finish trial' : 'Finish'}>
        {#if yesNo}
          {#if !answered}
            <button onclick={() => choose(true)}>Yes</button>
            <button onclick={() => choose(false)}>No</button>
          {/if}
        {:else}
          <button onclick={revealNext} disabled={complete || checking}>Reveal next node</button>
          {#if canGuess}
            <button onclick={undo} disabled={checking || shown || !path.length}>Undo last step</button>
          {/if}
        {/if}
      </RoundActions>
    {/if}
  </section>
{:else}
  <p>All rounds complete.</p>
  <div class="actions">
    <button class="primary" onclick={replay}>Play again</button>
    <button onclick={leave}>Saved quizzes</button>
  </div>
{/if}

<style>
  .progress { color: var(--muted); }
  .game { width: 100%; }
  h2 { margin: 0 0 12px; text-align: center; }
  .cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 12px; }
  .card { display: grid; align-content: center; justify-items: center; gap: 8px; min-height: 100px; padding: 14px; background: var(--panel); border: 1px solid var(--line); border-radius: var(--radius); }
  ol { padding-left: 26px; }
  li { margin: 5px 0; overflow-wrap: anywhere; }
  .next-node { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin: 14px 0; }
  .next-node input { flex: 1 1 12rem; min-width: 0; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin: 16px 0; }
  button { padding: 9px 13px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  button:disabled { opacity: 0.5; cursor: default; }
  .primary { background: var(--accent); color: white; }
</style>
