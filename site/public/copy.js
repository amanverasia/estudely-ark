// Read from the visible release information so a new edition has only one magnet and fingerprint.
if (navigator.clipboard && navigator.clipboard.writeText) {
  for (const button of document.querySelectorAll('[data-copy]')) {
    const magnet = button.dataset.copy === 'magnet';
    const source = document.querySelector(magnet ? 'a[href^="magnet:"]' : '#fingerprint');
    if (!source) continue;
    const label = button.textContent;
    let reset;
    button.hidden = false;
    button.setAttribute('aria-live', 'polite');
    button.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(magnet ? source.getAttribute('href') : source.textContent);
        button.textContent = 'Copied';
      } catch {
        button.textContent = magnet ? 'Copy the link manually' : 'Select the fingerprint to copy';
      }
      clearTimeout(reset);
      reset = setTimeout(() => { button.textContent = label; }, 3000);
    });
  }
}
