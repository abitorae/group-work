/* Pre-paint entrance class (roadmap item 14).
   Loaded as a classic <script src> in <head> so it runs before first paint;
   motion.css keys the entrance animation off these classes. Kept external so
   the Content-Security-Policy can use script-src 'self' with no inline code. */
document.documentElement.classList.add('m-enter');
setTimeout(() => document.documentElement.classList.add('m-enter-done'), 700);
