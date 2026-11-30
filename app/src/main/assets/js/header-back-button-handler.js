(function() {
    if (window.__animelibHeaderBackHandlerInjected) return;
    window.__animelibHeaderBackHandlerInjected = true;

    var BUTTON_SELECTOR = 'button.btn.is-icon.is-rounded.variant-header[type="button"], button.btn.is-icon.is-rounded.variant-header';
    var ARROW_SVG_SELECTOR = 'svg.svg-inline--fa.fa-arrow-left, svg.fa-arrow-left, svg[data-icon="arrow-left"]';

    function isElementVisible(el) {
        if (!el || !el.isConnected || el.disabled) {
            return false;
        }
        try {
            var selfStyle = window.getComputedStyle(el);
            if (!selfStyle || selfStyle.pointerEvents === 'none') {
                return false;
            }
            var rect = el.getBoundingClientRect();
            if (!rect || rect.width <= 0 || rect.height <= 0) {
                return false;
            }
            var current = el;
            while (current && current.nodeType === 1) {
                if (current.hidden || current.getAttribute('aria-hidden') === 'true') {
                    return false;
                }
                var style = current === el ? selfStyle : window.getComputedStyle(current);
                if (style) {
                    if (style.display === 'none' ||
                        style.visibility === 'hidden' ||
                        style.visibility === 'collapse' ||
                        parseFloat(style.opacity) === 0) {
                        return false;
                    }
                }
                current = current.parentElement;
            }
            return true;
        } catch (e) {
            return false;
        }
    }

    function findHeaderBackButton() {
        var buttons = document.querySelectorAll(BUTTON_SELECTOR);
        if (!buttons || buttons.length === 0) {
            return null;
        }
        for (var i = buttons.length - 1; i >= 0; i--) {
            var btn = buttons[i];
            if (!btn) continue;
            var typeAttr = btn.getAttribute('type');
            if (typeAttr && typeAttr.toLowerCase() !== 'button') {
                continue;
            }
            if (!btn.querySelector(ARROW_SVG_SELECTOR)) {
                continue;
            }
            if (isElementVisible(btn)) {
                return btn;
            }
        }
        return null;
    }

    window.__animelibClickHeaderBackButton = function() {
        try {
            var btn = findHeaderBackButton();
            if (!btn) {
                return false;
            }
            btn.click();
            return true;
        } catch (e) {
            return false;
        }
    };
})();
