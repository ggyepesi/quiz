<script>
  import { page } from '$app/state';
  import { onMount } from 'svelte';
  import { restoreSourceFieldVisibility, setSourceFieldVisibility, showSourceFields } from './sourceFieldVisibility.js';

  onMount(restoreSourceFieldVisibility);

  // The one site navigation. Every page shows the same destinations under the same names.
  const links = [
    { href: '/', label: 'Browse' },
    { href: '/quality', label: 'Quality' },
    { href: '/builder', label: 'Builder' },
    { href: '/configure', label: 'Configure quiz' },
    { href: '/play', label: 'Play quizzes' }
  ];
  const current = (href) => (href === '/' ? page.url.pathname === '/' : page.url.pathname.startsWith(href));
</script>

<header class="site">
  <a class="brand" href="/">Quiz</a>
  <nav aria-label="Site">
    {#each links as link}
      <a href={link.href} aria-current={current(link.href) ? 'page' : undefined}>{link.label}</a>
    {/each}
  </nav>
  <label class="source-fields">
    <input type="checkbox" checked={$showSourceFields}
      onchange={(event) => setSourceFieldVisibility(event.currentTarget.checked)} />
    Show source fields
  </label>
</header>

<style>
  .site {
    display: flex;
    align-items: center;
    gap: 22px;
    padding: 0 20px;
    min-height: 50px;
    background: var(--panel);
    border-bottom: 1px solid var(--line);
    flex: none;
  }
  .source-fields { margin-inline-start: auto; font-size: 0.875rem; white-space: nowrap; }
  .brand { font-weight: 650; font-size: 15px; color: var(--fg); letter-spacing: -0.01em; }
  .brand:hover { text-decoration: none; }
  nav { display: flex; gap: 6px; flex-wrap: wrap; }
  nav a {
    padding: 5px 12px;
    border-radius: 999px;
    color: var(--muted);
    font-weight: 550;
  }
  nav a:hover { text-decoration: none; background: var(--chip-bg); color: var(--fg); }
  nav a[aria-current='page'] { background: var(--accent-weak); color: var(--accent); }

  @media (max-width: 720px) {
    .site { flex-wrap: wrap; gap: 6px 12px; padding: 8px 14px; }
  }
</style>
