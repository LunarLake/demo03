(async function () {
  const element = document.getElementById('notificationModal');
  if (!element) return;
  const list = document.getElementById('notificationList');
  const read = document.getElementById('notificationRead');
  const error = document.getElementById('notificationError');
  const modal = bootstrap.Modal.getOrCreateInstance(element);

  try {
    const response = await fetch(element.dataset.unreadUrl);
    if (!response.ok) return;
    const result = await response.json();
    if (!result.success || !result.data.length) return;

    for (const notice of result.data) {
      const item = document.createElement('li');
      item.className = 'border-bottom pb-2 mb-2';
      const title = document.createElement('strong');
      title.textContent = notice.title;
      const message = document.createElement('div');
      message.className = 'small mb-1';
      message.textContent = notice.message;
      const link = document.createElement('a');
      link.href = notice.destination;
      link.textContent = '查看详情';
      item.append(title, message, link);
      list.append(item);
    }
    read.addEventListener('click', async function () {
      const body = new URLSearchParams();
      result.data.forEach(notice => body.append('ids', String(notice.id)));
      read.disabled = true;
      try {
        const response = await fetch(element.dataset.readUrl, {
          method: 'POST',
          headers: { 'X-CSRF-TOKEN': element.dataset.csrf },
          body: body
        });
        if (!response.ok || !(await response.json()).success) throw new Error();
        modal.hide();
      } catch (_) {
        error.textContent = '未能保存已读状态，请重试';
      } finally {
        read.disabled = false;
      }
    });
    modal.show();
  } catch (_) {
    // 通知查询失败时，保留当前页面操作，下次打开页面再查询。
  }
})();
