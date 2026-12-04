package instagram.group.instagram.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import instagram.group.instagram.model.Client;
import instagram.group.instagram.repository.ClientRepository;

// Tests du protocole texte entre le client et le serveur.
// La socket est simulée : on lui donne des commandes en entrée et on lit ce qu'elle renvoie.
@ExtendWith(MockitoExtension.class)
class UserHandlerTest
{
    @Mock
    private Socket socket;

    @Mock
    private InstagramServer server;

    @Mock
    private ClientRepository clientRepository;

    private ByteArrayOutputStream sortie;

    // exécute le handler avec les lignes données, comme si le client les envoyait,
    // et renvoie les lignes répondues par le serveur
    private List<String> executer(UserHandler handler, String... lignes) throws Exception
    {
        String entree = String.join("\n", lignes) + "\n";
        sortie = new ByteArrayOutputStream();
        when(socket.getInputStream()).thenReturn(new ByteArrayInputStream(entree.getBytes(StandardCharsets.UTF_8)));
        when(socket.getOutputStream()).thenReturn(sortie);

        handler.run();	// s'arrête quand il n'y a plus de lignes à lire

        return sortie.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private Client creerClient(String nickname, String email, String password)
    {
        Client client = new Client();
        client.setNickname(nickname);
        client.setEmail(email);
        client.setPassword(password);
        return client;
    }

    // ---------- connexion ----------

    @Test
    void login_identifiantsCorrects_connecteLUtilisateur() throws Exception
    {
        when(server.getClientRepository()).thenReturn(clientRepository);
        when(clientRepository.findByEmail("alice@mail.fr"))
            .thenReturn(Optional.of(creerClient("alice", "alice@mail.fr", "secret")));
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/login alice@mail.fr secret");

        assertEquals(List.of("LOGIN_SUCCESS|alice"), reponses);
        assertEquals("alice", handler.getUsername());
        verify(server).addActiveUser("alice", handler);
        verify(server).updateContactsForUser(handler);
    }

    @Test
    void login_mauvaisMotDePasse_renvoieUneErreur() throws Exception
    {
        when(server.getClientRepository()).thenReturn(clientRepository);
        when(clientRepository.findByEmail("alice@mail.fr"))
            .thenReturn(Optional.of(creerClient("alice", "alice@mail.fr", "secret")));
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/login alice@mail.fr faux");

        assertEquals(List.of("ERROR: Invalid identifiants"), reponses);
        verify(server, never()).addActiveUser(anyString(), any());
    }

    @Test
    void login_sansMotDePasse_renvoieLUsage() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/login alice@mail.fr");

        assertEquals(List.of("ERROR: Usage: /login email password"), reponses);
    }

    // ---------- inscription ----------

    @Test
    void register_nouveauCompte_enregistreLeClient() throws Exception
    {
        when(server.getClientRepository()).thenReturn(clientRepository);
        when(clientRepository.findByEmail("bob@mail.fr")).thenReturn(Optional.empty());
        when(clientRepository.findByNickname("bob")).thenReturn(Optional.empty());
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/register bob bob@mail.fr motdepasse");

        assertEquals(List.of("REGISTER_SUCCESS|bob"), reponses);
        ArgumentCaptor<Client> captor = ArgumentCaptor.forClass(Client.class);
        verify(clientRepository).save(captor.capture());
        Client client = captor.getValue();
        assertEquals("bob", client.getNickname());
        assertEquals("bob@mail.fr", client.getEmail());
        assertTrue(client.isStatus());
        verify(server).addActiveUser("bob", handler);
    }

    @Test
    void register_emailDejaUtilise_refuse() throws Exception
    {
        when(server.getClientRepository()).thenReturn(clientRepository);
        when(clientRepository.findByEmail("bob@mail.fr"))
            .thenReturn(Optional.of(creerClient("bob", "bob@mail.fr", "x")));
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/register bob2 bob@mail.fr motdepasse");

        assertEquals(List.of("ERROR: Email already exists"), reponses);
        verify(clientRepository, never()).save(any());
    }

    @Test
    void register_pseudoDejaUtilise_refuse() throws Exception
    {
        when(server.getClientRepository()).thenReturn(clientRepository);
        when(clientRepository.findByEmail("nouveau@mail.fr")).thenReturn(Optional.empty());
        when(clientRepository.findByNickname("bob"))
            .thenReturn(Optional.of(creerClient("bob", "bob@mail.fr", "x")));
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/register bob nouveau@mail.fr motdepasse");

        assertEquals(List.of("ERROR: Nickname already exists"), reponses);
        verify(clientRepository, never()).save(any());
    }

    // ---------- messages ----------

    @Test
    void message_sansConnexion_estRefuse() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "bonjour");

        assertEquals(List.of("ERROR: You must login first. Use /login email password"), reponses);
        verify(server, never()).broadcast(anyString(), any());
    }

    @Test
    void messagePrive_estTransmisAuServeur() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/user:alice", "/msg bob|salut");

        verify(server).sendDirectMessage("alice", "bob", "salut");
        assertEquals(List.of("MSG_SENT|bob|salut"), reponses);
    }

    @Test
    void messageATous_utiliseLeBroadcast() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        executer(handler, "/user:alice", "/msg ALL|bonjour tout le monde");

        verify(server).broadcast("alice|bonjour tout le monde", handler);
    }

    @Test
    void messageMalForme_renvoieLUsage() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/user:alice", "/msg bob sans barre");

        assertEquals(List.of("ERROR: Usage: /msg target|text"), reponses);
    }

    @Test
    void messageDeGroupe_estTransmisAuServeur() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/user:alice", "/gmsg projet|reunion a 14h");

        verify(server).sendGroupMessage("alice", "projet", "reunion a 14h");
        assertEquals(List.of("MSG_GROUP_SENT|projet|reunion a 14h"), reponses);
    }

    // ---------- groupes ----------

    @Test
    void ajoutMembre_reussi_confirmeAuClient() throws Exception
    {
        when(server.addMemberToGroup("projet", "carol", "alice")).thenReturn(null);
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/user:alice", "/add_member projet carol");

        assertEquals(List.of("MEMBER_ADDED|projet|carol"), reponses);
    }

    @Test
    void ajoutMembre_refuse_renvoieLErreurDuServeur() throws Exception
    {
        when(server.addMemberToGroup("projet", "carol", "bob"))
            .thenReturn("Only the group admin can add members");
        UserHandler handler = new UserHandler(socket, server);

        List<String> reponses = executer(handler, "/user:bob", "/add_member projet carol");

        assertEquals(List.of("ERROR: Only the group admin can add members"), reponses);
    }

    // ---------- déconnexion ----------

    @Test
    void exit_arreteLaLectureEtRetireLUtilisateur() throws Exception
    {
        UserHandler handler = new UserHandler(socket, server);

        executer(handler, "exit", "/user:alice");

        verify(server, never()).addActiveUser(anyString(), any());	// la ligne après exit n'est pas lue
        verify(server).deleteUser(handler);
        verify(socket).close();
    }
}
