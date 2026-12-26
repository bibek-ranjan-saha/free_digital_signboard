'use strict';

const share = document.getElementById('share');
const status = document.getElementById('share-status');
const url = document.querySelector('link[rel="canonical"]').href;
if (navigator.share || navigator.clipboard) {
  share.hidden = false;
  share.addEventListener('click', async () => {
    try {
      if (navigator.share) {
        await navigator.share({ title: 'Free Digital Signboard for Android TV', url });
      } else {
        await navigator.clipboard.writeText(url);
        status.textContent = 'Project link copied.';
      }
    } catch (error) {
      if (error.name !== 'AbortError') status.textContent = 'Could not share the link.';
    }
  });
}
