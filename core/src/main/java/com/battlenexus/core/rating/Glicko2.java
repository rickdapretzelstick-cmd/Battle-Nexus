package com.battlenexus.core.rating;

import java.util.List;

/**
 * Glicko-2 rating system, implemented from Mark Glickman's paper
 * "Example of the Glicko-2 system" (2022 revision). Ratings are on the familiar
 * Glicko scale (default 1500 / 350 / 0.06).
 */
public final class Glicko2 {
    /** Conversion factor between the Glicko and Glicko-2 scales. */
    private static final double SCALE = 173.7178;
    private static final double CONVERGENCE = 1e-6;

    private final double tau;

    /** @param tau system constant limiting volatility change; Glickman suggests 0.3–1.2 */
    public Glicko2(double tau) {
        if (tau <= 0) throw new IllegalArgumentException("tau must be positive");
        this.tau = tau;
    }

    public Glicko2() {
        this(0.5);
    }

    public record Rating(double rating, double deviation, double volatility) {
        public static Rating initial() {
            return new Rating(1500.0, 350.0, 0.06);
        }
    }

    /** One game against an opponent, from the rated player's point of view. */
    public record Result(Rating opponent, double score) {
        public Result {
            if (score != 0.0 && score != 0.5 && score != 1.0) {
                throw new IllegalArgumentException("score must be 0, 0.5 or 1");
            }
        }
        public static Result win(Rating opp) { return new Result(opp, 1.0); }
        public static Result loss(Rating opp) { return new Result(opp, 0.0); }
        public static Result draw(Rating opp) { return new Result(opp, 0.5); }
    }

    /** Rates one player over one rating period. An empty result list only increases deviation. */
    public Rating update(Rating player, List<Result> results) {
        double mu = (player.rating() - 1500.0) / SCALE;
        double phi = player.deviation() / SCALE;
        double sigma = player.volatility();

        if (results.isEmpty()) {
            double phiStar = Math.sqrt(phi * phi + sigma * sigma);
            return new Rating(player.rating(), Math.min(phiStar * SCALE, 350.0), sigma);
        }

        double vInv = 0.0;
        double deltaSum = 0.0;
        for (Result r : results) {
            double muJ = (r.opponent().rating() - 1500.0) / SCALE;
            double phiJ = r.opponent().deviation() / SCALE;
            double g = g(phiJ);
            double e = expected(mu, muJ, g);
            vInv += g * g * e * (1 - e);
            deltaSum += g * (r.score() - e);
        }
        double v = 1.0 / vInv;
        double delta = v * deltaSum;

        double newSigma = newVolatility(phi, sigma, v, delta);
        double phiStar = Math.sqrt(phi * phi + newSigma * newSigma);
        double newPhi = 1.0 / Math.sqrt(1.0 / (phiStar * phiStar) + 1.0 / v);
        double newMu = mu + newPhi * newPhi * deltaSum;

        return new Rating(newMu * SCALE + 1500.0, newPhi * SCALE, newSigma);
    }

    /** Probability that a player with rating {@code a} beats {@code b}. Used for matchmaking quality. */
    public static double winProbability(Rating a, Rating b) {
        double mu = (a.rating() - 1500.0) / SCALE;
        double muJ = (b.rating() - 1500.0) / SCALE;
        double phiJ = Math.hypot(a.deviation(), b.deviation()) / SCALE;
        return expected(mu, muJ, g(phiJ));
    }

    private double newVolatility(double phi, double sigma, double v, double delta) {
        double a = Math.log(sigma * sigma);
        double phi2 = phi * phi;
        double delta2 = delta * delta;

        java.util.function.DoubleUnaryOperator f = x -> {
            double ex = Math.exp(x);
            double denom = phi2 + v + ex;
            return ex * (delta2 - phi2 - v - ex) / (2 * denom * denom) - (x - a) / (tau * tau);
        };

        double bigA = a;
        double bigB;
        if (delta2 > phi2 + v) {
            bigB = Math.log(delta2 - phi2 - v);
        } else {
            int k = 1;
            while (f.applyAsDouble(a - k * tau) < 0) k++;
            bigB = a - k * tau;
        }

        double fA = f.applyAsDouble(bigA);
        double fB = f.applyAsDouble(bigB);
        while (Math.abs(bigB - bigA) > CONVERGENCE) {
            double bigC = bigA + (bigA - bigB) * fA / (fB - fA);
            double fC = f.applyAsDouble(bigC);
            if (fC * fB <= 0) {
                bigA = bigB;
                fA = fB;
            } else {
                fA = fA / 2;
            }
            bigB = bigC;
            fB = fC;
        }
        return Math.exp(bigA / 2);
    }

    private static double g(double phi) {
        return 1.0 / Math.sqrt(1.0 + 3.0 * phi * phi / (Math.PI * Math.PI));
    }

    private static double expected(double mu, double muJ, double g) {
        return 1.0 / (1.0 + Math.exp(-g * (mu - muJ)));
    }
}
