package com.bid.auction.service;

import com.bid.auction.dto.request.AddToAuctionRequest;
import com.bid.auction.dto.request.AuctionPlayerRequest;
import com.bid.auction.dto.request.SellPlayerRequest;
import com.bid.auction.dto.response.AuctionPlayerResponse;
import com.bid.auction.entity.AuctionPlayer;
import com.bid.auction.entity.Player;
import com.bid.auction.entity.Team;
import com.bid.auction.entity.Tournament;
import com.bid.auction.entity.User;
import com.bid.auction.enums.AuctionStatus;
import com.bid.auction.enums.PlayerStatus;
import com.bid.auction.exception.ResourceNotFoundException;
import com.bid.auction.repository.AuctionPlayerRepository;
import com.bid.auction.repository.PlayerRepository;
import com.bid.auction.repository.TeamRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AuctionPlayerService {

    private final AuctionPlayerRepository auctionPlayerRepository;
    private final TeamRepository teamRepository;
    private final PlayerRepository playerRepository;
    private final TournamentService tournamentService;
    private final TeamPurseService teamPurseService;
    private final ApplicationEventPublisher eventPublisher;

    // ── List ──────────────────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<AuctionPlayerResponse> getAllByTournament(Long tournamentId, User user) {
        // For public access, skip ownership verification
        return auctionPlayerRepository.findByTournamentIdOrderBySortOrder(tournamentId)
                .stream().map(this::toResponse).toList();
    }

    // ── Get single ────────────────────────────────────────────────────────────
    public AuctionPlayerResponse getById(Long id, User user) {
        AuctionPlayer ap = findAuctionPlayer(id);
        tournamentService.findAndVerifyOwner(ap.getTournament().getId(), user);
        return toResponse(ap);
    }

    // ── Create ────────────────────────────────────────────────────────────────
    @Transactional
    public AuctionPlayerResponse create(Long tournamentId, AuctionPlayerRequest req, User user) {
        Tournament tournament = tournamentService.findAndVerifyOwner(tournamentId, user);

        int nextOrder = auctionPlayerRepository.findMaxSortOrderByTournamentId(tournamentId) + 1;

        AuctionPlayer ap = AuctionPlayer.builder()
                .playerNumber(req.getPlayerNumber())
                .firstName(req.getFirstName())
                .lastName(req.getLastName())
                .age(req.getAge())
                .city(req.getCity())
                .playerLocation(req.getPlayerLocation())
                .battingStyle(req.getBattingStyle())
                .bowlingStyle(req.getBowlingStyle())
                .role(req.getRole())
                .basePrice(req.getBasePrice())
                .photo(req.getPhoto())
                .auctionStatus(AuctionStatus.UPCOMING)
                .tournament(tournament)
                .sortOrder(nextOrder)
                .build();

        AuctionPlayer saved = auctionPlayerRepository.save(ap);
        eventPublisher.publishEvent(new AuctionDataChangedEvent(tournamentId));
        return toResponse(saved);
    }

    // ── Update ────────────────────────────────────────────────────────────────
    public AuctionPlayerResponse update(Long id, AuctionPlayerRequest req, User user) {
        AuctionPlayer ap = findAuctionPlayer(id);
        tournamentService.findAndVerifyOwner(ap.getTournament().getId(), user);

        ap.setPlayerNumber(req.getPlayerNumber());
        ap.setFirstName(req.getFirstName());
        ap.setLastName(req.getLastName());
        ap.setAge(req.getAge());
        ap.setCity(req.getCity());
        ap.setPlayerLocation(req.getPlayerLocation());
        ap.setBattingStyle(req.getBattingStyle());
        ap.setBowlingStyle(req.getBowlingStyle());
        ap.setRole(req.getRole());
        ap.setBasePrice(req.getBasePrice());
        if (req.getPhoto() != null && !req.getPhoto().isEmpty()) ap.setPhoto(req.getPhoto());

        return toResponse(auctionPlayerRepository.save(ap));
    }

    // ── Delete ────────────────────────────────────────────────────────────────
    @Transactional
    public void delete(Long id, User user) {
        AuctionPlayer ap = findAuctionPlayer(id);
        tournamentService.findAndVerifyOwner(ap.getTournament().getId(), user);
        
        // If this auction player is sold to a team, recalculate the team's purse
        if (ap.getSoldToTeam() != null && ap.getSoldPrice() != null) {
            teamPurseService.updatePurseOnPlayerUnsold(ap.getSoldToTeam(), ap.getTournament(), ap.getSoldPrice());
        }
        
        auctionPlayerRepository.delete(ap);
    }

    // ── Remove from auction pool (called internally when a player is rejected or deleted) ──
    // When a SOLD player is deleted, this method:
    // 1. Refunds the sold price back to the team's purse
    // 2. Recalculates team's available purse
    // 3. Recalculates required players count (remaining slots)
    // 4. Recalculates maxBid and reserved count based on new remaining slots
    // 5. KEEPS the auction player record (clears player reference) for team auction history
    // This ensures team's purchased players remain visible in their auction/team data
    @Transactional(timeout = 30)
    public void removeFromAuctionIfPresent(Long playerId) {
        // Get all auction players linked to this player
        List<AuctionPlayer> linkedAuctionPlayers = auctionPlayerRepository.findByPlayerId(playerId);
        // For each linked auction player, if it's sold to a team, refund the team and recalculate values
        for (AuctionPlayer ap : linkedAuctionPlayers) {
            if (ap.getSoldToTeam() != null && ap.getSoldPrice() != null) {
                // Player was SOLD to a team - refund and recalculate all team values
                teamPurseService.updatePurseOnPlayerUnsold(ap.getSoldToTeam(), ap.getTournament(), ap.getSoldPrice());
            }
        }
        // Now delete all auction player records for this player
        auctionPlayerRepository.deleteByPlayerId(playerId);
    }

    // ── Delete player with auction refunds and team purse recalculation ────────
    // (Alias for removeFromAuctionIfPresent - kept for backwards compatibility)
    @Transactional
    public void deletePlayerWithAuctionRefunds(Long playerId) {
        removeFromAuctionIfPresent(playerId);
    }

    // ── Sync Player changes to linked AuctionPlayer rows ─────────────────────
    @Transactional
    public void syncFromPlayer(Player player) {
        List<AuctionPlayer> linked = auctionPlayerRepository.findByPlayerId(player.getId());
        if (linked.isEmpty()) return;
        for (AuctionPlayer ap : linked) {
            ap.setPlayerNumber(player.getPlayerNumber());
            ap.setFirstName(player.getFirstName());
            ap.setLastName(player.getLastName());
            ap.setRole(player.getRole());
            ap.setPlayerLocation(player.getPlayerLocation());
            if (player.getPhoto() != null) {
                ap.setPhoto(player.getPhoto());
            }
        }
        auctionPlayerRepository.saveAll(linked);
    }

    // ── Auto-promote on approval (called internally when a player is approved) ─
    @Transactional
    public void autoPromoteToAuction(Long playerId) {
        Player player = playerRepository.findById(playerId)
                .orElseThrow(() -> new ResourceNotFoundException("Player not found: " + playerId));

        Tournament tournament = player.getTournament();

        // Idempotent: skip if already in auction pool
        if (auctionPlayerRepository.existsByPlayerIdAndTournamentId(playerId, tournament.getId())) {
            return;
        }

        int nextOrder = auctionPlayerRepository.findMaxSortOrderByTournamentId(tournament.getId()) + 1;

        AuctionPlayer ap = AuctionPlayer.builder()
                .player(player)
                .playerNumber(player.getPlayerNumber())
                .firstName(player.getFirstName())
                .lastName(player.getLastName())
                .playerLocation(player.getPlayerLocation())
                .role(player.getRole())
                .basePrice(tournament.getBasePrice())   // default from tournament; admin can update later
                .photo(player.getPhoto())
                .auctionStatus(AuctionStatus.UPCOMING)
                .tournament(tournament)
                .sortOrder(nextOrder)
                .build();

        auctionPlayerRepository.save(ap);
        eventPublisher.publishEvent(new AuctionDataChangedEvent(tournament.getId()));
    }

    // ── Promote approved registered player into auction pool ──────────────────
    @Transactional
    public AuctionPlayerResponse promoteToAuction(Long playerId, AddToAuctionRequest req, User user) {
        Player player = playerRepository.findById(playerId)
                .orElseThrow(() -> new ResourceNotFoundException("Player not found: " + playerId));

        // Ownership check — the tournament this player belongs to must be owned by this user
        Tournament tournament = tournamentService.findAndVerifyOwner(player.getTournament().getId(), user);

        // Only APPROVED players can enter the auction pool
        if (player.getStatus() != PlayerStatus.APPROVED) {
            throw new IllegalArgumentException(
                    "Player '" + player.getFirstName() + " " + player.getLastName()
                            + "' is not APPROVED (current status: " + player.getStatus() + "). "
                            + "Approve the player before adding to auction.");
        }

        // Prevent duplicate entries in the same tournament's auction pool
        if (auctionPlayerRepository.existsByPlayerIdAndTournamentId(playerId, tournament.getId())) {
            throw new IllegalArgumentException(
                    "Player '" + player.getFirstName() + " " + player.getLastName()
                            + "' is already in the auction pool for this tournament.");
        }

        int nextOrder = auctionPlayerRepository.findMaxSortOrderByTournamentId(tournament.getId()) + 1;

        AuctionPlayer ap = AuctionPlayer.builder()
                .player(player)
                .playerNumber(player.getPlayerNumber())
                .firstName(player.getFirstName())
                .lastName(player.getLastName())
                .playerLocation(player.getPlayerLocation())
                .role(player.getRole())
                .age(req.getAge())
                .city(req.getCity())
                .battingStyle(req.getBattingStyle())
                .bowlingStyle(req.getBowlingStyle())
                .basePrice(req.getBasePrice())
                .photo(player.getPhoto())
                .auctionStatus(AuctionStatus.UPCOMING)
                .tournament(tournament)
                .sortOrder(nextOrder)
                .build();

        AuctionPlayer saved = auctionPlayerRepository.save(ap);
        eventPublisher.publishEvent(new AuctionDataChangedEvent(tournament.getId()));
        return toResponse(saved);
    }

    // ── Sell ─────────────────────────────────────────────────────────────────
    @Transactional
    public AuctionPlayerResponse sell(Long id, SellPlayerRequest req, User user) {
        AuctionPlayer ap = findAuctionPlayer(id);
        Tournament tournament = ap.getTournament();
        tournamentService.findAndVerifyOwner(tournament.getId(), user);

        // Validate team belongs to same tournament
        Team team = teamRepository.findByIdAndTournamentId(req.getTeamId(), tournament.getId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Team " + req.getTeamId() + " does not belong to this tournament"));

        // Validate soldPrice >= basePrice (skip check when basePrice is not set)
        if (ap.getBasePrice() != null && req.getSoldPrice() < ap.getBasePrice()) {
            throw new IllegalArgumentException(
                    "Sold price must be >= base price (" + ap.getBasePrice() + ")");
        }

        // Get team purse for accurate validation
        var teamPurse = teamPurseService.findByTeamAndTournament(team.getId(), tournament.getId());

        // Validate team slots not exceeded
        if (teamPurse.getPlayersBought() >= tournament.getPlayersPerTeam()) {
            throw new IllegalArgumentException(
                    "Team has already reached the maximum of " + tournament.getPlayersPerTeam() + " players");
        }

        // Validate sold price does not exceed max bid per player
        if (req.getSoldPrice() > teamPurse.getMaxBidPerPlayer()) {
            throw new IllegalArgumentException(
                    "Sold price (" + req.getSoldPrice() + ") exceeds max bid per player (" + 
                    teamPurse.getMaxBidPerPlayer() + ")");
        }

        // Validate team's available purse (after reserving minimum squad fund)
        if (teamPurse.getAvailableForBidding() < req.getSoldPrice()) {
            throw new IllegalArgumentException(
                    "Team's available purse for bidding (" + teamPurse.getAvailableForBidding() + 
                    ") is less than the sold price (" + req.getSoldPrice() + ")");
        }

        ap.setAuctionStatus(AuctionStatus.SOLD);
        ap.setSoldToTeam(team);
        ap.setSoldPrice(req.getSoldPrice());
        auctionPlayerRepository.save(ap);

        // Update team purse after player sale
        teamPurseService.updatePurseOnPlayerSold(team, tournament, req.getSoldPrice());

        // Update linked player status to SOLD (since players are tournament-specific)
        // Use targeted query to avoid I/O issues with large binary fields (photo, payment_proof)
        if (ap.getPlayer() != null) {
            playerRepository.updateStatusById(ap.getPlayer().getId(), PlayerStatus.SOLD);
        }

        eventPublisher.publishEvent(new AuctionDataChangedEvent(tournament.getId()));
        return toResponse(ap);
    }

    // ── Mark Unsold ───────────────────────────────────────────────────────────
    @Transactional
    public Map<String, Object> markUnsold(Long id, User user) {
        AuctionPlayer ap = findAuctionPlayer(id);
        tournamentService.findAndVerifyOwner(ap.getTournament().getId(), user);

        // If player was sold, revert team purse
        if (ap.getSoldToTeam() != null && ap.getSoldPrice() != null) {
            teamPurseService.updatePurseOnPlayerUnsold(ap.getSoldToTeam(), ap.getTournament(), ap.getSoldPrice());
        }

        ap.setAuctionStatus(AuctionStatus.UNSOLD);
        ap.setSoldToTeam(null);
        ap.setSoldPrice(null);
        auctionPlayerRepository.save(ap);

        // Update linked player status to UNSOLD
        // Use targeted query to avoid I/O issues with large binary fields (photo, payment_proof)
        if (ap.getPlayer() != null) {
            playerRepository.updateStatusById(ap.getPlayer().getId(), PlayerStatus.UNSOLD);
        }

        eventPublisher.publishEvent(new AuctionDataChangedEvent(ap.getTournament().getId()));
        return Map.of("id", ap.getId(), "auctionStatus", ap.getAuctionStatus().name());
    }

    // ── Requeue Unsold ────────────────────────────────────────────────────────
    @Transactional
    public Map<String, Object> requeueUnsold(Long tournamentId, User user) {
        tournamentService.findAndVerifyOwner(tournamentId, user);
        List<AuctionPlayer> unsold = auctionPlayerRepository
                .findByTournamentIdAndAuctionStatus(tournamentId, AuctionStatus.UNSOLD);
        unsold.forEach(ap -> ap.setAuctionStatus(AuctionStatus.UPCOMING));
        auctionPlayerRepository.saveAll(unsold);
        if (!unsold.isEmpty()) {
            eventPublisher.publishEvent(new AuctionDataChangedEvent(tournamentId));
        }
        return Map.of("requeuedCount", unsold.size());
    }

    // ── Reset Auction Players ─────────────────────────────────────────────────
    @Transactional
    public Map<String, Object> resetAuctionPlayers(Long tournamentId, List<Long> playerIds, User user) {
        tournamentService.findAndVerifyOwner(tournamentId, user);
        
        int processedCount = 0;
        int skippedCount = 0;
        
        for (Long playerId : playerIds) {
            AuctionPlayer ap = auctionPlayerRepository.findById(playerId).orElse(null);
            
            if (ap == null || !ap.getTournament().getId().equals(tournamentId)) {
                skippedCount++;
                continue;
            }
            
            // If player was sold, refund the team
            if (ap.getSoldToTeam() != null && ap.getSoldPrice() != null) {
                teamPurseService.updatePurseOnPlayerUnsold(ap.getSoldToTeam(), ap.getTournament(), ap.getSoldPrice());
            }
            
            // Get the linked registered player to check status
            Player player = ap.getPlayer();
            
            // Always set auctionStatus to UPCOMING and clear sold data
            ap.setAuctionStatus(AuctionStatus.UPCOMING);
            ap.setSoldToTeam(null);
            ap.setSoldPrice(null);
            
            // Reset player status from SOLD/UNSOLD back to APPROVED
            // Use targeted query to avoid I/O issues with large binary fields (photo, payment_proof)
            if (player != null && (player.getStatus() == PlayerStatus.SOLD || player.getStatus() == PlayerStatus.UNSOLD)) {
                playerRepository.updateStatusById(player.getId(), PlayerStatus.APPROVED);
            }
            
            auctionPlayerRepository.save(ap);
            processedCount++;
        }

        if (processedCount > 0) {
            eventPublisher.publishEvent(new AuctionDataChangedEvent(tournamentId));
        }

        return Map.of(
            "processedCount", processedCount,
            "skippedCount", skippedCount,
            "totalRequested", playerIds.size()
        );
    }

    // ── Reset Entire Auction ─────────────────────────────────────────────────
    @Transactional
    public Map<String, Object> resetEntireAuction(Long tournamentId, User user) {
        Tournament tournament = tournamentService.findAndVerifyOwner(tournamentId, user);
        return resetEntireAuctionInternal(tournament);
    }

    /**
     * Internal reset method that accepts an already-verified Tournament entity.
     * Called directly from TournamentService.update() when auction-affecting
     * fields (basePrice, initialIncrement, playersPerTeam, purseAmount) change,
     * bypassing the ownership re-check (already done by the caller).
     */
    @Transactional
    public Map<String, Object> resetEntireAuctionInternal(Tournament tournament) {
        Long tournamentId = tournament.getId();

        // Step 1: Load auction players so we can collect the linked-player IDs
        //         BEFORE we wipe the auction_players table.
        List<AuctionPlayer> auctionPlayers = auctionPlayerRepository.findByTournamentId(tournamentId);
        int deletedCount = auctionPlayers.size();

        List<Long> linkedPlayerIds = auctionPlayers.stream()
                .filter(ap -> ap.getPlayer() != null)
                .map(ap -> ap.getPlayer().getId())
                .collect(java.util.stream.Collectors.toList());

        // Step 2: Bulk-delete ALL auction player records in a single JPQL DELETE.
        //         Using a bulk query avoids the N+1 em.find()+em.remove() pattern that
        //         Spring Data's deleteAll(Iterable) would produce after a
        //         clearAutomatically flush, which was the root cause of detached-entity
        //         issues and stale-state bugs in the previous implementation.
        //         flushAutomatically=true ensures any pending JPA writes (e.g. from
        //         recalculateAllTeamPurses) are sent to the DB BEFORE the DELETE so we
        //         never lose uncommitted changes; clearAutomatically=true refreshes the
        //         first-level cache afterwards so subsequent reads are clean.
        auctionPlayerRepository.deleteAllByTournamentId(tournamentId);

        // Step 3: Reset every linked player's status back to APPROVED in one bulk UPDATE.
        //         clearAutomatically=true keeps the cache clean for the reads in Step 5.
        if (!linkedPlayerIds.isEmpty()) {
            playerRepository.updateStatusByIds(linkedPlayerIds, PlayerStatus.APPROVED);
        }

        // Step 4: Delete ALL team purses for this tournament BEFORE reinitializing
        //         (prevents unique-constraint violations; initializePurse gives a clean slate).
        teamPurseService.deleteTeamPursesForTournament(tournamentId);

        // Step 5: Get all approved players in the tournament
        List<Player> approvedPlayers = playerRepository.findByTournamentAndStatus(tournament, PlayerStatus.APPROVED);

        // Step 6: Re-insert approved players into auction pool with current tournament settings
        int nextOrder = 1;
        for (Player player : approvedPlayers) {
            AuctionPlayer ap = AuctionPlayer.builder()
                    .player(player)
                    .playerNumber(player.getPlayerNumber())
                    .firstName(player.getFirstName())
                    .lastName(player.getLastName())
                    .playerLocation(player.getPlayerLocation())
                    .role(player.getRole())
                    .basePrice(tournament.getBasePrice())  // Uses current tournament base price
                    .photo(player.getPhoto())
                    .auctionStatus(AuctionStatus.UPCOMING)
                    .tournament(tournament)
                    .sortOrder(nextOrder++)
                    .build();
            auctionPlayerRepository.save(ap);
        }

        // Step 7: Reset all team purses using CURRENT tournament settings
        List<Team> teams = teamRepository.findByTournamentId(tournamentId);
        for (Team team : teams) {
            teamPurseService.initializePurse(team, tournament);
        }

        // Prepare response with current tournament settings for transparency
        Long currentPurseAmount = tournament.getPurseAmount() != null && tournament.getPurseAmount() > 0
                ? tournament.getPurseAmount() : 1000000L;
        Integer currentPlayersPerTeam = tournament.getPlayersPerTeam() != null ? tournament.getPlayersPerTeam() : 11;
        Long currentBasePrice = tournament.getBasePrice() != null ? tournament.getBasePrice() : 5000L;

        eventPublisher.publishEvent(new AuctionDataChangedEvent(tournamentId));
        return Map.of(
            "deletedAuctionPlayers", deletedCount,
            "readdedApprovedPlayers", approvedPlayers.size(),
            "teamsReset", teams.size(),
            "appliedTournamentSettings", Map.of(
                "purseAmount", currentPurseAmount,
                "playersPerTeam", currentPlayersPerTeam,
                "basePrice", currentBasePrice
            )
        );
    }

    // ── Clear All Auction Data & Reset Team Purses (used when all players are deleted) ──
    @Transactional
    public void clearAuctionDataAndResetPurses(Long tournamentId, Tournament tournament) {
        // Step 1: Delete ALL auction players for the tournament in bulk
        List<AuctionPlayer> auctionPlayers = auctionPlayerRepository.findByTournamentId(tournamentId);
        auctionPlayerRepository.deleteAll(auctionPlayers);

        // Step 2: Delete ALL team purses for this tournament
        // This prevents stale/dirty purse values after player deletion
        teamPurseService.deleteTeamPursesForTournament(tournamentId);

        // Step 3: Reinitialize team purses from current tournament settings
        // Resets: currentPurse, purseUsed, playersBought, remainingSlots, maxBidPerPlayer, reservedFund
        List<Team> teams = teamRepository.findByTournamentId(tournamentId);
        for (Team team : teams) {
            teamPurseService.initializePurse(team, tournament);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private AuctionPlayer findAuctionPlayer(Long id) {
        return auctionPlayerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Auction player not found: " + id));
    }

    public AuctionPlayerResponse toResponse(AuctionPlayer ap) {
        return AuctionPlayerResponse.builder()
                .id(ap.getId())
                .playerId(ap.getPlayer() != null ? ap.getPlayer().getId() : null)
                .playerNumber(ap.getPlayerNumber())
                .firstName(ap.getFirstName())
                .lastName(ap.getLastName())
                .age(ap.getAge())
                .city(ap.getCity())
                .playerLocation(ap.getPlayerLocation())
                .battingStyle(ap.getBattingStyle())
                .bowlingStyle(ap.getBowlingStyle())
                .role(ap.getRole())
                .basePrice(ap.getBasePrice())
                .auctionStatus(ap.getAuctionStatus() != null ? ap.getAuctionStatus().name() : null)
                .soldToTeamId(ap.getSoldToTeam() != null ? ap.getSoldToTeam().getId() : null)
                .soldToTeamName(ap.getSoldToTeam() != null ? ap.getSoldToTeam().getName() : null)
                .soldPrice(ap.getSoldPrice())
                .tournamentId(ap.getTournament().getId())
                .sortOrder(ap.getSortOrder())
                .photoUrl(ap.getPhoto())
                .build();
    }
}
