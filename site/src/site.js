(function () {
  var root = document.documentElement;
  document.querySelector('.theme').addEventListener('click', function () {
    var set = root.getAttribute('data-theme');
    var dark = set ? set === 'dark' : matchMedia('(prefers-color-scheme: dark)').matches;
    var next = dark ? 'light' : 'dark';
    root.setAttribute('data-theme', next);
    try { localStorage.setItem('beamcam-theme', next); } catch (e) {}
  });

  var ua = navigator.userAgent;
  var os = /Android/i.test(ua) ? 'android' : /Windows/i.test(ua) ? 'windows' : /Ubuntu|Debian/i.test(ua) ? 'deb' : /Fedora/i.test(ua) ? 'rpm' : 'any';
  document.querySelectorAll('[data-for]').forEach(function (el) {
    el.hidden = el.getAttribute('data-for').split(' ').indexOf(os) < 0;
  });

  document.querySelectorAll('.cmp').forEach(function (cmp) {
    var range = cmp.querySelector('.cmp-range'), left = cmp.querySelector('.cmp-tag-l'), right = cmp.querySelector('.cmp-tag-r');
    var touched = false, start = null;
    function set(v) {
      cmp.style.setProperty('--split', v + '%');
      left.style.opacity = v < 28 ? 0 : 1;
      right.style.opacity = v > 72 ? 0 : 1;
    }
    range.addEventListener('input', function () { touched = true; set(+range.value); });
    range.addEventListener('pointerdown', function () { touched = true; });
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    // One slow sweep after loading shows that the picture can be dragged; it stops for good on the first touch.
    function sweep(t) {
      if (touched) return;
      if (start === null) start = t;
      var p = (t - start) / 3200;
      var v = p >= 1 ? 50 : 50 + 24 * Math.sin(p * 2 * Math.PI);
      set(v); range.value = v;
      if (p < 1) requestAnimationFrame(sweep);
    }
    // Start the sweep when the picture comes into view, so it is not missed further down the page.
    if ('IntersectionObserver' in window) {
      var seen = new IntersectionObserver(function (entries) {
        if (entries[0].isIntersecting) { seen.disconnect(); setTimeout(function () { requestAnimationFrame(sweep); }, 600); }
      }, { threshold: 0.6 });
      seen.observe(cmp);
    } else {
      setTimeout(function () { requestAnimationFrame(sweep); }, 900);
    }
  });
})();
