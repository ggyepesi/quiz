<script>
  import QuizPrompt from './QuizPrompt.svelte';

  let { field, example = false } = $props();
</script>

<aside aria-label="Hint" aria-live="polite" class="clue">
  {#if example}<p>Clue for one possible answer</p>{/if}
  <QuizPrompt fields={[field]} />
</aside>

<style>
  .clue { padding: 8px; margin-top: 8px; border: 1px solid var(--line); border-radius: var(--radius-sm); }
  p { color: var(--muted); margin: 0 0 4px; }
</style>
