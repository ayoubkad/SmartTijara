"use client";

import React, { useState } from "react";
import {
  motion,
  AnimatePresence,
  useReducedMotion,
  type Variants,
} from "framer-motion";
import {
  ArrowRight,
  Mail,
  Lock,
  User,
  Sparkles,
  Shield,
  Zap,
  Phone,
} from "lucide-react";

const LUNA = {
  highlight: "#A7EBF2",
  teal: "#54ACBF",
  steel: "#26658C",
  deep: "#023859",
  midnight: "#011C40",
} as const;

const inputClassName =
  "w-full rounded-xl border border-[#26658C] bg-black/25 px-10 py-3 text-white placeholder:text-[#26658C]/70 transition-[box-shadow,border-color] focus:border-[#54ACBF] focus:outline-none focus:ring-2 focus:ring-[#54ACBF]/35";

function formVariants(reduceMotion: boolean): Variants {
  if (reduceMotion) {
    return {
      enter: { opacity: 0 },
      center: { opacity: 1 },
      exit: { opacity: 0 },
    };
  }
  return {
    enter: (direction: number) =>
      direction === 0
        ? { opacity: 1, x: 0, filter: "blur(0px)" }
        : {
            x: direction > 0 ? 56 : -56,
            opacity: 0,
            filter: "blur(8px)",
          },
    center: {
      x: 0,
      opacity: 1,
      filter: "blur(0px)",
    },
    exit: (direction: number) => ({
      x: direction < 0 ? 56 : -56,
      opacity: 0,
      filter: "blur(8px)",
    }),
  };
}

export default function AuthPage() {
  const [isLogin, setIsLogin] = useState(true);
  const [direction, setDirection] = useState(0);
  const reduceMotion = useReducedMotion();

  const variants = formVariants(!!reduceMotion);

  const springTransition = reduceMotion
    ? { duration: 0.2 }
    : { type: "spring" as const, stiffness: 360, damping: 34, mass: 0.82 };

  function switchToRegister() {
    setDirection(1);
    setIsLogin(false);
  }

  function switchToLogin() {
    setDirection(-1);
    setIsLogin(true);
  }

  return (
    <div
      className="min-h-screen w-full flex items-center justify-center relative overflow-hidden font-sans"
      style={{
        background: `linear-gradient(165deg, ${LUNA.deep} 0%, ${LUNA.midnight} 55%, #000814 100%)`,
      }}
    >
      {/* Animated soft orbs */}
      <motion.div
        aria-hidden
        animate={
          reduceMotion
            ? {}
            : {
                scale: [1, 1.08, 1],
                opacity: [0.12, 0.2, 0.12],
              }
        }
        transition={{ duration: 10, repeat: Infinity, ease: "easeInOut" }}
        className="pointer-events-none absolute -top-[18%] -left-[12%] h-[min(520px,85vw)] w-[min(520px,85vw)] rounded-full blur-[100px]"
        style={{ backgroundColor: LUNA.steel }}
      />
      <motion.div
        aria-hidden
        animate={
          reduceMotion
            ? {}
            : {
                scale: [1, 1.12, 1],
                opacity: [0.1, 0.18, 0.1],
              }
        }
        transition={{
          duration: 12,
          repeat: Infinity,
          ease: "easeInOut",
          delay: 1.2,
        }}
        className="pointer-events-none absolute -bottom-[22%] -right-[10%] h-[min(600px,95vw)] w-[min(600px,95vw)] rounded-full blur-[120px]"
        style={{ backgroundColor: LUNA.teal }}
      />
      <motion.div
        aria-hidden
        animate={
          reduceMotion
            ? {}
            : {
                scale: [1, 1.06, 1],
                x: [0, 24, 0],
                y: [0, -18, 0],
              }
        }
        transition={{ duration: 14, repeat: Infinity, ease: "easeInOut" }}
        className="pointer-events-none absolute top-1/3 right-[8%] h-[280px] w-[280px] rounded-full blur-[90px]"
        style={{ backgroundColor: LUNA.steel, opacity: 0.14 }}
      />

      <div className="relative z-10 mx-auto flex w-full max-w-5xl flex-col gap-10 p-4 md:flex-row md:gap-12 md:p-8">
        <div className="hidden flex-1 flex-col justify-center md:flex">
          <motion.div
            initial={reduceMotion ? false : { opacity: 0, x: -28 }}
            animate={{ opacity: 1, x: 0 }}
            transition={{ duration: 0.55, ease: [0.22, 1, 0.36, 1] }}
          >
            <h1 className="mb-6 text-5xl font-bold leading-tight text-white">
              Bienvenue dans <br />
              <span style={{ color: LUNA.teal }}>l&apos;univers LUNA</span>
            </h1>
            <p
              className="mb-10 max-w-md text-lg"
              style={{ color: `${LUNA.highlight}cc` }}
            >
              Cliquez sur &quot;Sign in&quot; ou &quot;Create account&quot; sous le formulaire pour
              voir la transition dynamique entre les deux modes.
            </p>

            <div className="space-y-5">
              {[
                {
                  icon: Sparkles,
                  title: "Design élégant",
                  desc: "Palette teal & bleu profond, lisible en dark mode.",
                },
                {
                  icon: Zap,
                  title: "Animations fluides",
                  desc: "Framer Motion pour des passages naturels entre les états.",
                },
                {
                  icon: Shield,
                  title: "Expérience soignée",
                  desc: "Cartes qui réagissent au survol pour guider le regard.",
                },
              ].map((feature, i) => (
                <motion.div
                  key={feature.title}
                  initial={reduceMotion ? false : { opacity: 0, y: 12 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{
                    delay: 0.08 * i,
                    duration: 0.45,
                    ease: [0.22, 1, 0.36, 1],
                  }}
                  whileHover={
                    reduceMotion
                      ? {}
                      : {
                          y: -6,
                          x: 4,
                          boxShadow: `0 0 0 1px ${LUNA.highlight}55, 0 16px 48px -20px ${LUNA.highlight}33`,
                          transition: {
                            type: "spring",
                            stiffness: 420,
                            damping: 22,
                          },
                        }
                  }
                  className="flex cursor-default items-center rounded-2xl border border-[#26658C]/40 bg-[#023859]/70 p-4 transition-colors hover:border-[#A7EBF2]/45"
                >
                  <div
                    className="mr-4 flex h-12 w-12 shrink-0 items-center justify-center rounded-full bg-[#011C40]/90"
                  >
                    <feature.icon
                      className="h-6 w-6"
                      style={{ color: LUNA.highlight }}
                    />
                  </div>
                  <div>
                    <h3 className="font-semibold text-white">{feature.title}</h3>
                    <p className="text-sm text-[#54ACBF]">{feature.desc}</p>
                  </div>
                </motion.div>
              ))}
            </div>
          </motion.div>
        </div>

        <div className="flex flex-1 justify-center md:justify-end">
          <motion.div
            layout
            className="relative w-full max-w-md overflow-hidden rounded-3xl border border-[#26658C]/50 bg-[#023859]/70 p-8 shadow-2xl backdrop-blur-xl"
            style={{
              boxShadow: `0 24px 80px -28px rgba(0,0,0,0.65), 0 0 0 1px rgba(38,101,140,0.25) inset`,
            }}
          >
            <AnimatePresence mode="wait" custom={direction}>
              <motion.div
                key={isLogin ? "login" : "register"}
                custom={direction}
                variants={variants}
                initial="enter"
                animate="center"
                exit="exit"
                transition={springTransition}
                className="flex flex-col"
              >
                <div className="mb-8">
                  <h2 className="mb-2 text-3xl font-bold text-white">
                    {isLogin ? "Sign In" : "Create Account"}
                  </h2>
                  <p className="text-[#54ACBF]">
                    {isLogin
                      ? "Heureux de vous revoir."
                      : "Créez votre compte en quelques secondes."}
                  </p>
                </div>

                <form
                  className="flex flex-grow flex-col space-y-5"
                  onSubmit={(e) => e.preventDefault()}
                >
                  <AnimatePresence initial={false}>
                    {!isLogin && (
                      <motion.div
                        key="extra-fields"
                        initial={{ opacity: 0, height: 0 }}
                        animate={{ opacity: 1, height: "auto" }}
                        exit={{ opacity: 0, height: 0 }}
                        transition={{
                          duration: 0.32,
                          ease: [0.22, 1, 0.36, 1],
                        }}
                        className="space-y-5 overflow-hidden"
                      >
                        <div className="space-y-2">
                          <label
                            className="text-sm text-[#A7EBF2]"
                            htmlFor="luna-name"
                          >
                            Nom complet
                          </label>
                          <div className="relative">
                            <User className="pointer-events-none absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-[#26658C]" />
                            <input
                              id="luna-name"
                              type="text"
                              placeholder="John Doe"
                              className={inputClassName}
                              autoComplete="name"
                            />
                          </div>
                        </div>
                        <div className="space-y-2">
                          <label
                            className="text-sm text-[#A7EBF2]"
                            htmlFor="luna-phone"
                          >
                            Téléphone
                          </label>
                          <div className="relative">
                            <Phone className="pointer-events-none absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-[#26658C]" />
                            <input
                              id="luna-phone"
                              type="tel"
                              placeholder="+212600000000"
                              className={inputClassName}
                              autoComplete="tel"
                            />
                          </div>
                        </div>
                      </motion.div>
                    )}
                  </AnimatePresence>

                  <div className="space-y-2">
                    <label
                      className="text-sm text-[#A7EBF2]"
                      htmlFor="luna-email"
                    >
                      Email
                    </label>
                    <div className="relative">
                      <Mail className="pointer-events-none absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-[#26658C]" />
                      <input
                        id="luna-email"
                        type="email"
                        placeholder="john@example.com"
                        className={inputClassName}
                        autoComplete="email"
                      />
                    </div>
                  </div>

                  <div className="space-y-2">
                    <label
                      className="text-sm text-[#A7EBF2]"
                      htmlFor="luna-password"
                    >
                      Mot de passe
                    </label>
                    <div className="relative">
                      <Lock className="pointer-events-none absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-[#26658C]" />
                      <input
                        id="luna-password"
                        type="password"
                        placeholder="••••••••"
                        className={inputClassName}
                        autoComplete={
                          isLogin ? "current-password" : "new-password"
                        }
                      />
                    </div>
                  </div>

                  {isLogin && (
                    <div className="flex justify-end pt-1">
                      <a
                        href="#"
                        className="text-sm text-[#54ACBF] transition-colors hover:text-[#A7EBF2]"
                      >
                        Forgot password?
                      </a>
                    </div>
                  )}

                  <motion.button
                    type="submit"
                    whileHover={reduceMotion ? {} : { scale: 1.02 }}
                    whileTap={reduceMotion ? {} : { scale: 0.96 }}
                    transition={{ type: "spring", stiffness: 500, damping: 28 }}
                    className="group relative mt-4 flex w-full items-center justify-center overflow-hidden rounded-xl bg-[#A7EBF2] py-3.5 font-semibold text-[#011C40] shadow-[0_12px_32px_-12px_rgba(167,235,242,0.55)]"
                  >
                    <span className="relative z-10 flex items-center gap-2">
                      {isLogin ? "Sign In" : "Create Account"}
                      <ArrowRight className="h-5 w-5 transition-transform duration-200 group-hover:translate-x-1.5" />
                    </span>
                  </motion.button>
                </form>

                <p className="mt-8 text-center text-sm text-[#A7EBF2]/85">
                  {isLogin ? "Pas encore de compte ? " : "Déjà un compte ? "}
                  <button
                    type="button"
                    onClick={isLogin ? switchToRegister : switchToLogin}
                    className="font-semibold text-[#54ACBF] underline-offset-4 transition-colors hover:text-[#A7EBF2] hover:underline"
                  >
                    {isLogin ? "Create account" : "Sign in"}
                  </button>
                </p>
              </motion.div>
            </AnimatePresence>
          </motion.div>
        </div>
      </div>
    </div>
  );
}
