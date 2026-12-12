package love.nairain.huawei.kaka

import org.json.JSONObject

/** Matches only rendered mall controls. The official page still owns the countdown and submission. */
internal object KakaMallPage {
    fun script(origin: String, action: String, title: String = "", cost: Int = 0): String = """
        (() => {
          if (location.origin !== ${JSONObject.quote(origin)} || document.hidden) return null;
          const action = ${JSONObject.quote(action)};
          const title = ${JSONObject.quote(title)};
          const cost = $cost;
          const key = "__huaweiTrimKakaAttempt";
          const text = node => (node.innerText || "").replace(/\s+/g, " ").trim();
          const visible = node => node.getClientRects().length > 0 &&
            getComputedStyle(node).visibility === "visible" && !node.closest("[hidden],[aria-hidden=true]");
          const leaves = root => Array.from(root.querySelectorAll("*")).filter(node =>
            node instanceof HTMLElement && visible(node) && text(node) &&
            !Array.from(node.children).some(child => visible(child) && text(child)));
          const price = value => /^(?:[1-9]\d*|[1-9]\d{0,2}(?:,\d{3})+)$/.test(value)
            ? Number(value.replace(/,/g, "")) : 0;
          const exact = (nodes, label) => nodes.filter(node => text(node) === label);
          const isDisabled = node => node.closest("[disabled],[aria-disabled=true],[inert]") ||
            getComputedStyle(node).pointerEvents === "none";

          const cards = () => {
            if (!document.body) return [];
            const nodes = leaves(document.body);
            const terms = exact(nodes, "兑换须知");
            return terms.flatMap(term => {
              for (let root = term.parentElement; root && root !== document.body; root = root.parentElement) {
                if (terms.some(other => other !== term && root.contains(other))) break;
                const content = nodes.filter(node => root.contains(node));
                const position = content.indexOf(term);
                const labels = content.map(text);
                const names = labels.slice(0, position).filter(label => /[\u3400-\u9fff]/.test(label));
                if (names.length !== 1) continue;
                const redeem = exact(content, "立即兑换");
                for (let start = position + 2; start <= labels.length; start++) {
                  const amounts = labels.slice(position + 1, start).map(price).filter(Boolean);
                  if (amounts.length !== 1) continue;
                  const countdown = labels.slice(start).join(" ").match(
                    /^(\d{2})\s*:\s*([0-5]\d)\s*:\s*([0-5]\d)(?:\s|$)/
                  );
                  if (!countdown && (redeem.length !== 1 || start !== labels.indexOf("立即兑换"))) continue;
                  const seconds = countdown ? Number(countdown[1]) * 3600 +
                    Number(countdown[2]) * 60 + Number(countdown[3]) : null;
                  return [{ title: names[0], cost: amounts[0], seconds, redeem: redeem.length === 1 ? redeem[0] : null }];
                }
              }
              return [];
            });
          };

          const stop = () => {
            const attempt = window[key];
            if (!attempt) return;
            document.removeEventListener("pointerdown", attempt.cancel, true);
            document.removeEventListener("keydown", attempt.cancel, true);
            clearTimeout(attempt.expiry);
            delete window[key];
          };
          if (action === "stop") { stop(); return null; }
          if (action === "verify") {
            const attempt = window[key];
            if (!attempt || attempt.title !== title || attempt.cost !== cost) return "stopped";
            stop();
            return "verified";
          }

          const products = cards();
          if (action === "list") return products.filter(card => card.seconds > 0)
            .map(({ title, cost, seconds }) => ({ title, cost, seconds }));
          const matches = products.filter(card => card.title === title && card.cost === cost);
          if (matches.length !== 1) return "missing";
          const card = matches[0];
          if (card.seconds > 0) return card.seconds;
          if (!card.redeem || isDisabled(card.redeem)) return "waiting";
          if (action === "read") return "ready";
          if (action !== "open") return null;
          const nodes = leaves(document.body);
          if (exact(nodes, "确认兑换").length || window[key]) return "mismatch";
          const cancel = event => { if (event.isTrusted) stop(); };
          window[key] = { title, cost, cancel, expiry: setTimeout(stop, 3000) };
          document.addEventListener("pointerdown", cancel, true);
          document.addEventListener("keydown", cancel, true);
          card.redeem.click();
          return "opened";
        })()
    """.trimIndent()
}
