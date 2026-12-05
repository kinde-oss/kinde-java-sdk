package com.kinde.servlet;

import com.kinde.agents.client.KindeAgentAuthorizationRequiredException;
import com.kinde.agents.client.KindeAgentClient;
import java.io.IOException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class KindeAgentClientCallbackServlet extends HttpServlet {
    public static final String CLIENT_CONTEXT_ATTRIBUTE = KindeAgentClient.class.getName();

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {
        String error = request.getParameter("error");
        if (error != null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Authorization was not completed");
            return;
        }
        Object clientValue = getServletContext().getAttribute(CLIENT_CONTEXT_ATTRIBUTE);
        if (!(clientValue instanceof KindeAgentClient client)) {
            throw new ServletException("No KindeAgentClient is registered in the servlet context");
        }
        try {
            client.completeAuthorization(
                    request.getParameter("code"),
                    request.getParameter("state"),
                    request.getParameter("iss"));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ServletException("Kinde agent token exchange was interrupted", exception);
        } catch (IllegalArgumentException exception) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid authorization response");
            return;
        } catch (KindeAgentAuthorizationRequiredException exception) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Start authorization again");
            return;
        } catch (IOException exception) {
            throw new ServletException("Kinde agent token exchange failed", exception);
        }
        response.setContentType("text/html");
        response.getWriter().write("<!doctype html><title>Connected</title>You can close this window.");
    }
}
