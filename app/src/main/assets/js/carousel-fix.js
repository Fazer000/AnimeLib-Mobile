(function() {
    if (window.__carouselFixInjected) return;
    window.__carouselFixInjected = true;

    // Не переопределяем touch-action с !important: React/JS-карусели (Swiper, Embla и др.)
    // намеренно задают touch-action: pan-y, чтобы Chromium не перехватывал горизонтальный драг
    // и не отправлял pointercancel посреди прокрутки.
    var style = document.createElement('style');
    style.id = 'animelib-carousel-fix-style';
    style.textContent = [
        '* { -webkit-tap-highlight-color: transparent; }',
        'img, a { -webkit-user-drag: none !important; user-drag: none !important; }'
    ].join('\n');

    function injectStyle() {
        var host = document.head || document.documentElement;
        if (host && !document.getElementById('animelib-carousel-fix-style')) {
            host.appendChild(style);
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', injectStyle, { once: true });
    } else {
        injectStyle();
    }

    function notifyDisallowIntercept() {
        try {
            if (window.AndroidInterface && window.AndroidInterface.disallowInterceptTouch) {
                window.AndroidInterface.disallowInterceptTouch();
            }
        } catch (e) {}
    }

    function isInsideInteractiveScroller(target) {
        var el = target && target.nodeType === 1 ? target : (target ? target.parentElement : null);
        var depth = 0;
        while (el && el !== document.body && el !== document.documentElement && depth < 14) {
            try {
                if (el.matches && el.matches(
                    '.swiper, .swiper-container, .swiper-wrapper, .embla, .splide, .keen-slider, ' +
                    '.slick-slider, .owl-carousel, [class*="carousel"], [class*="swiper"], [data-carousel]'
                )) {
                    return true;
                }
                var cs = window.getComputedStyle(el);
                if (cs) {
                    var ta = cs.touchAction;
                    if (ta === 'pan-y' || ta === 'none' || ta === 'pan-left' || ta === 'pan-right') {
                        return true;
                    }
                    if (el.scrollWidth > el.clientWidth + 2 &&
                        (cs.overflowX === 'auto' || cs.overflowX === 'scroll' || cs.overflowX === 'overlay')) {
                        return true;
                    }
                    if (el.scrollTop > 0 && el.scrollHeight > el.clientHeight + 2 &&
                        (cs.overflowY === 'auto' || cs.overflowY === 'scroll' || cs.overflowY === 'overlay')) {
                        return true;
                    }
                }
            } catch (e) {}
            el = el.parentElement;
            depth++;
        }
        return false;
    }

    function initTouchFix() {
        var startX = 0, startY = 0, disallowed = false;

        document.addEventListener('touchstart', function(e) {
            disallowed = false;
            if (e.touches && e.touches.length === 1) {
                startX = e.touches[0].clientX;
                startY = e.touches[0].clientY;
                if (isInsideInteractiveScroller(e.target)) {
                    disallowed = true;
                    notifyDisallowIntercept();
                }
            }
        }, { passive: true, capture: true });

        document.addEventListener('touchmove', function(e) {
            if (disallowed || !e.touches || e.touches.length !== 1) return;
            var dx = Math.abs(e.touches[0].clientX - startX);
            var dy = Math.abs(e.touches[0].clientY - startY);
            if (dx > 6 && dx >= dy * 0.8) {
                disallowed = true;
                notifyDisallowIntercept();
            }
        }, { passive: true, capture: true });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', initTouchFix, { once: true });
    } else {
        initTouchFix();
    }
})();
