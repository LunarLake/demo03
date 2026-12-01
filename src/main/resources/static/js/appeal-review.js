(() => {
  document.querySelectorAll('[data-appeal-review]').forEach((form) => {
    const replacement = form.querySelector('[data-replacement]');
    const { status, note } = form.elements;
    const required = form.querySelector('[data-note-required]');

    function validateNote() {
      const message = status.value === 'UPHELD' ? '请填写拒绝申诉的理由。' : '请填写具体的复核意见。';
      note.setCustomValidity(note.required && !note.value.trim() ? message : '');
    }

    function syncNote() {
      note.required = status.value === 'UPHELD' || Boolean(replacement);
      required.hidden = !note.required;
      validateNote();
    }

    status.addEventListener('change', syncNote);
    note.addEventListener('input', validateNote);
    syncNote();
    if (!replacement) return;

    const { replacementRoomId: room, replacementStart: start, replacementEnd: end } = form.elements;
    const arrange = replacement.querySelector('[data-arrange]');
    const fields = replacement.querySelector('[data-replacement-fields]');
    const date = replacement.querySelector('[data-replacement-date]');
    const message = replacement.querySelector('[data-availability-message]');
    const refresh = replacement.querySelector('[data-refresh-slots]');
    let request;
    let available;

    function resetTimes() {
      available = null;
      for (const select of [start, end]) {
        select.replaceChildren(new Option('请选择', ''));
        select.disabled = true;
      }
    }

    async function loadAvailability() {
      request?.abort();
      resetTimes();
      message.textContent = '';
      refresh.hidden = true;
      if (fields.disabled) return;
      if (!room.value || !date.value || !date.validity.valid) {
        message.textContent = '选好房间和日期后，即可查看空闲时段。';
        return;
      }

      const current = new AbortController();
      request = current;
      const url = new URL(replacement.dataset.availabilityUrl, document.baseURI);
      url.search = new URLSearchParams({ appealId: form.elements.id.value, roomId: room.value, date: date.value });
      message.textContent = '正在查询空闲时段…';
      try {
        const response = await fetch(url, { signal: current.signal, cache: 'no-store' });
        const result = await response.json();
        if (current.signal.aborted) return;
        refresh.hidden = false;
        if (!response.ok || !result.success) {
          message.textContent = result.message || '查询失败，请刷新空闲时段后重试。';
          return;
        }
        available = result.data;
        const { windows, minUnits } = available;
        if (!windows.length) {
          message.textContent = '当天没有可预约的时段，请更换日期或房间。';
          return;
        }
        message.textContent = '可预约时段 ' + windows.map((times) => `${times[0]}–${times.at(-1)}`).join('、');
        for (const times of windows) {
          for (const time of times.slice(0, -minUnits)) {
            start.add(new Option(time, `${date.value}T${time}`));
          }
        }
        start.disabled = false;
      } catch {
        if (current.signal.aborted) return;
        message.textContent = '未能查询空闲时段，请刷新后重试。';
        refresh.hidden = false;
      }
    }

    function syncReplacement() {
      const accepted = status.value === 'REVOKED';
      replacement.hidden = !accepted;
      if (!accepted) arrange.checked = false;
      fields.hidden = fields.disabled = !arrange.checked;
      loadAvailability();
    }

    status.addEventListener('change', syncReplacement);
    arrange.addEventListener('change', syncReplacement);
    room.addEventListener('change', loadAvailability);
    date.addEventListener('change', loadAvailability);
    refresh.addEventListener('click', loadAvailability);
    start.addEventListener('change', () => {
      end.replaceChildren(new Option('请选择', ''));
      end.disabled = !start.value;
      if (!start.value) return;
      const time = start.value.slice(-5);
      const { windows, minUnits, maxUnits } = available;
      const times = windows.find((window) => window.includes(time));
      const index = times.indexOf(time);
      for (const boundary of times.slice(index + minUnits, index + maxUnits + 1)) {
        end.add(new Option(boundary, `${date.value}T${boundary}`));
      }
    });
    form.addEventListener('submit', (event) => {
      if (!fields.disabled && (!start.value || !end.value)) {
        event.preventDefault();
        if (!refresh.hidden) refresh.focus();
      }
    });
    syncReplacement();
  });
})();
