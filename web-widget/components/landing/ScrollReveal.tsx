'use client';

import { useSyncExternalStore, type ReactNode } from 'react';
import { motion, useReducedMotion } from 'framer-motion';

const subscribeToHydration = () => () => {};
const clientHydrationSnapshot = () => true;
const serverHydrationSnapshot = () => false;

// Match the server's first render before applying a browser-only motion preference.
function useHydratedReducedMotion() {
  const preference = useReducedMotion();
  const hydrated = useSyncExternalStore(subscribeToHydration, clientHydrationSnapshot, serverHydrationSnapshot);
  return hydrated && preference;
}

interface ScrollRevealProps {
  children: ReactNode;
  className?: string;
  delay?: number;
  duration?: number;
  variant?: 'fade-up' | 'scale-up' | 'fade-in';
  id?: string;
  'aria-labelledby'?: string;
  'aria-label'?: string;
}

export function ScrollReveal({
  children,
  className = '',
  delay = 0,
  duration = 0.32,
  variant = 'fade-up',
  id,
  'aria-labelledby': ariaLabelledby,
  'aria-label': ariaLabel,
}: ScrollRevealProps) {
  const shouldReduceMotion = useHydratedReducedMotion();

  const variants = {
    'fade-up': {
      hidden: { opacity: 0.95, y: shouldReduceMotion ? 0 : 8 },
      visible: { opacity: 1, y: 0 },
    },
    'scale-up': {
      hidden: { opacity: 0.95, scale: shouldReduceMotion ? 1 : 0.97, y: shouldReduceMotion ? 0 : 14 },
      visible: { opacity: 1, scale: 1, y: 0 },
    },
    'fade-in': {
      hidden: { opacity: 0.95 },
      visible: { opacity: 1 },
    },
  };

  return (
    <motion.div
      className={`landing-reveal ${className}`}
      id={id}
      aria-labelledby={ariaLabelledby}
      aria-label={ariaLabel}
      initial={shouldReduceMotion ? false : "hidden"}
      animate={shouldReduceMotion ? "visible" : undefined}
      whileInView="visible"
      viewport={{ once: true, amount: 0.05, margin: '0px 0px -30px 0px' }}
      transition={{
        duration: shouldReduceMotion ? 0 : duration,
        delay: shouldReduceMotion ? 0 : delay,
        ease: [0.16, 1, 0.3, 1],
      }}
      variants={variants[variant]}
    >
      {children}
    </motion.div>
  );
}

export function StaggerContainer({
  children,
  className = '',
  delay = 0,
  stagger = 0.08,
  as = 'div',
  id,
  'aria-label': ariaLabel,
}: {
  children: ReactNode;
  className?: string;
  delay?: number;
  stagger?: number;
  as?: 'div' | 'ol' | 'ul';
  id?: string;
  'aria-label'?: string;
}) {
  const shouldReduceMotion = useHydratedReducedMotion();
  const Component = as === 'ol' ? motion.ol : as === 'ul' ? motion.ul : motion.div;

  return (
    <Component
      className={`landing-reveal ${className}`}
      id={id}
      aria-label={ariaLabel}
      initial={shouldReduceMotion ? false : "hidden"}
      animate={shouldReduceMotion ? "visible" : undefined}
      whileInView="visible"
      viewport={{ once: true, amount: 0.05, margin: '0px 0px -30px 0px' }}
      transition={{
        staggerChildren: shouldReduceMotion ? 0 : stagger,
        delayChildren: shouldReduceMotion ? 0 : delay,
      }}
    >
      {children}
    </Component>
  );
}

export function StaggerItem({
  children,
  className = '',
  as = 'div',
  id,
}: {
  children: ReactNode;
  className?: string;
  as?: 'div' | 'li' | 'article';
  id?: string;
}) {
  const shouldReduceMotion = useHydratedReducedMotion();
  const Component = as === 'li' ? motion.li : as === 'article' ? motion.article : motion.div;

  return (
    <Component
      className={`landing-reveal ${className}`}
      id={id}
      variants={{
        hidden: { opacity: 0.95, y: shouldReduceMotion ? 0 : 8 },
        visible: {
          opacity: 1,
          y: 0,
          transition: {
            duration: shouldReduceMotion ? 0 : 0.3,
            ease: [0.16, 1, 0.3, 1],
          },
        },
      }}
    >
      {children}
    </Component>
  );
}
