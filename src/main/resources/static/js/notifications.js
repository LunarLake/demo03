(async function () {
  async function markRead({ readUrl, csrf }, ids) {
    const body = new URLSearchParams();
    ids.forEach(id => body.append('ids', String(id)));
    const response = await fetch(readUrl, {
      method: 'POST',
      keepalive: true,
      headers: { 'X-CSRF-TOKEN': csrf },
      body
    });
    if (!response.ok || !(await response.json()).success) throw new Error();
  }

  const detailStatus = document.getElementById('notificationDetailStatus');
  if (detailStatus?.dataset.id) {
    try {
      await markRead(detailStatus.dataset, [detailStatus.dataset.id]);
      detailStatus.textContent = '已读';
    } catch (_) {
      detailStatus.textContent = '未能保存已读状态，请刷新后重试';
    }
  }

  const element = document.getElementById('notificationModal');
  if (!element) return;
  const list = document.getElementById('notificationList');
  const read = document.getElementById('notificationRead');
  const error = document.getElementById('notificationError');
  const modal = bootstrap.Modal.getOrCreateInstance(element);
  let notices = [];

  async function loadUnread() {
    read.disabled = true;
    list.replaceChildren();
    error.textContent = '';
    try {
      const response = await fetch(element.dataset.unreadUrl);
      if (!response.ok) throw new Error();
      const result = await response.json();
      if (!result.success || !Array.isArray(result.data)) throw new Error();
      notices = result.data;
      if (!notices.length) {
        modal.hide();
        return;
      }

      for (const notice of notices) {
        const item = document.createElement('li');
        item.className = 'border-bottom pb-2 mb-2';
        const title = document.createElement('strong');
        title.textContent = notice.title;
        const time = document.createElement('time');
        time.className = 'd-block small text-muted';
        time.dateTime = notice.createdAt;
        time.textContent = notice.createdAt.slice(0, 16).replace('T', ' ');
        const message = document.createElement('div');
        message.className = 'small text-break mb-1';
        message.textContent = notice.message;
        const link = document.createElement('a');
        link.href = `${element.dataset.historyUrl}/${notice.id}`;
        link.textContent = '查看详情';
        item.append(title, time, message, link);
        list.append(item);
      }
      read.disabled = false;
      modal.show();
    } catch (_) {
      modal.hide();
    }
  }

  read.addEventListener('click', async function () {
    error.textContent = '';
    read.disabled = true;
    try {
      await markRead(element.dataset, notices.map(notice => notice.id));
      modal.hide();
    } catch (_) {
      error.textContent = '未能保存已读状态，请重试';
      read.disabled = false;
    }
  });
  window.addEventListener('pageshow', event => {
    if (event.persisted) loadUnread();
  });
  await loadUnread();
})();
