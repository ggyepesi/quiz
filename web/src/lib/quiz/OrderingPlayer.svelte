<script>
  import QuizPrompt from './QuizPrompt.svelte';
  import QuizPromptProblem from './QuizPromptProblem.svelte';
  import RoundActions from './RoundActions.svelte';
  import { promptRecovery } from './promptRecovery.svelte.js';

  let { game, replay, leave, finish = null } = $props();
  let round = $state(0);
  let permutation = $state.raw(null);
  let checked = $state(false);
  let correct = $state(false);
  let score = $state(0);
  const recovery = promptRecovery();

  const cards = $derived(permutation ?? game.rounds[round] ?? []);
  const done = $derived(round >= game.rounds.length);
  const sort = $derived(game.sort.map(term =>
    `${term.label} (${term.direction === 'DESCENDING' ? 'descending' : 'ascending'})`).join(', then '));

  function move(index, direction) {
    const other = index + direction;
    if (checked || other < 0 || other >= cards.length) return;
    const reordered = [...cards];
    [reordered[index], reordered[other]] = [reordered[other], reordered[index]];
    permutation = reordered;
  }

  function check() {
    if (checked || recovery.current) return;
    correct = cards.every((card, index) => index === 0 || cards[index - 1].rank <= card.rank);
    if (correct) score++;
    permutation = [...cards].sort((a, b) => a.rank - b.rank);
    checked = true;
  }

  function next() {
    recovery.clear();
    permutation = null;
    checked = false;
    round++;
    if (round === game.rounds.length) finish?.(`${score} of ${game.rounds.length} rounds correct.`);
  }
</script>

{#if done}
  <p role="status">{score} of {game.rounds.length} rounds correct.</p>
  <RoundActions>
    <button onclick={replay}>Play again</button>
    <button onclick={leave}>Saved quizzes</button>
  </RoundActions>
{:else}
  <p>Round {round + 1} of {game.rounds.length}</p>
  <p>Order the cards by <strong>{sort}</strong>.</p>
  <QuizPromptProblem {recovery} skip={next} {leave} skipLabel="Skip round" />
  <ol aria-label="Card order" inert={!!recovery.current}>
    {#each cards as card, index (card.id)}
      <li>
        <div>
          <QuizPrompt fields={card.prompts} compact onFailure={(issue) => recovery.report(issue, card.id)} />
          {#if checked}<p class="values">{card.sortValues.join(' · ')}</p>{/if}
        </div>
        {#if !checked}
          <div class="moves">
            <button disabled={index === 0} onclick={() => move(index, -1)} aria-label={`Move card ${index + 1} up`}>Move up</button>
            <button disabled={index === cards.length - 1} onclick={() => move(index, 1)} aria-label={`Move card ${index + 1} down`}>Move down</button>
          </div>
        {/if}
      </li>
    {/each}
  </ol>
  {#if checked}<p role="status">{correct ? 'Correct.' : 'Correct order shown above.'}</p>{/if}
  <RoundActions advance={recovery.current ? null : checked ? next : check}
    advanceLabel={!checked ? 'Check' : round + 1 === game.rounds.length ? 'Finish' : 'Next'} />
{/if}

<style>
  ol { width: min(100%, 42rem); padding-left: 1.7rem; }
  li { border: 1px solid var(--line-strong); border-radius: var(--radius-sm); padding: 10px; margin-bottom: 8px; }
  li > div { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
  .moves { justify-content: flex-end; }
  .moves button { padding: 5px 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .values { width: 100%; color: var(--muted); margin: 0; }
</style>
